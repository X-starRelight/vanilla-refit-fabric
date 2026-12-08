package com.tt23xrstudio.vanilla_refit_fabric.client.model;

import com.tt23xrstudio.vanilla_refit_fabric.util.FaceUvMath;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;

/**
 * 把模板 quad 的 UV 重映到方块原始模型（{@code block/<name>_side} / {@code _side_alt}）同朝向的面上。
 *
 * <p>只服务单贴图目标（栏杆）：原版栏杆贴图的 UV 布局是给“整面”设计的，旧路径按玻璃模板的
 * 相对区域换图，PBR 材质包重画布局后部件会采到空白 / 半截区域。这里改为直接查资源栈里实际
 * 生效的原版模型面（材质包自带模型时取包的），把源面的 UV 函数按位置映射到模板面上。
 *
 * <p><b>缓存：</b>每 (部件, quad 下标) 的成功结果缓存在 {@link AtomicReferenceArray} 里，命中时
 * 只写 UV 与材质，热路径不再分配平面 / UV 数组。只缓存成功——失败可能只是源模型尚未烘焙完成
 * （资源重载的头几帧），下一帧必须重试。缓存生命周期 = 包装实例生命周期 = 一次资源重载，
 * 因此不需要失效。并发下允许良性竞争：同一格最多被重复计算一次，写入的都是等价结果。
 *
 * <p>任何一环拿不到（源模型未登记 / 未烘好、该朝向没有源面、角片水平面、拟合退化）都返回
 * {@code false}，调用方退回旧的 {@link QuadRetexture} 路径。
 */
final class PaneOriginalUv {

    /** 部件总数（四个方向的上下半 + 四个角）。 */
    private static final int PIECE_COUNT = 12;

    /** 缓存每部件预留的 quad 槽位；模板当前每部件最多 4 个 quad，留足余量。 */
    private static final int QUADS_PER_PIECE = 8;

    /** 方块注册表 id；按它查询 {@link PaneFaceSources} 登记的原始模型源面。 */
    private final Identifier blockId;

    /** 材质半透明标记（栏杆 false），写到重映后的 {@link Material.Baked} 上。 */
    private final boolean translucent;

    /**
     * 成功映射缓存：下标 {@code piece * QUADS_PER_PIECE + quadIndex}。
     *
     * <p>只放成功结果，失败留空以允许下一帧重试；数组长度多留 8 格余量。
     */
    private final AtomicReferenceArray<Mapped> cache =
            new AtomicReferenceArray<>(PIECE_COUNT * QUADS_PER_PIECE + 8);

    /**
     * @param blockId 方块注册表 id，用于解析原始 {@code *_side} / {@code *_side_alt} 源模型
     * @param translucent 材质半透明标记
     */
    PaneOriginalUv(Identifier blockId, boolean translucent) {
        this.blockId = blockId;
        this.translucent = translucent;
    }

    /** 尝试把模板 quad 的 UV 重映到原始模型源面；成功返回 true（已写 UV + 材质）。 */
    boolean apply(QuadEmitter emitter, BakedQuad quad, int piece, int quadIndex) {
        if (piece < 0 || piece >= PIECE_COUNT || quadIndex < 0 || quadIndex >= QUADS_PER_PIECE) {
            return false;   // 模板契约外（部件或 quad 数超限）：退回旧路径
        }
        int index = piece * QUADS_PER_PIECE + quadIndex;
        Mapped cached = cache.get(index);
        if (cached != null) {
            write(emitter, cached);
            return true;
        }
        Direction facing = QuadFacing.of(quad);
        if (facing == null) {
            return false;
        }
        int dir = sourceDir(piece, facing);
        if (dir < 0) {
            return false;   // 角片的水平面保持模板设计（含 rot90 的 1:1 条带映射）
        }
        List<BakedQuad> sources = PaneFaceSources.faces(blockId, dir, facing);
        if (sources == null || sources.isEmpty()) {
            return false;   // 未登记 / 未烘好 / 该朝向没有源面：都退回旧路径
        }
        double[][] targetPlane = planePoints(quad, facing);
        FaceUvMath.FaceKind targetKind = classify(targetPlane);
        BakedQuad source = null;
        double[][] sourcePlane = null;
        boolean absolute = false;
        BakedQuad sameKind = null;
        double[][] sameKindPlane = null;
        BakedQuad first = null;
        double[][] firstPlane = null;
        // 选源面，按优先级取“第一个满足该档”的候选：
        // 1. 两轴包围盒都包含模板面 → 可做绝对映射（按位置取源 UV 子区域，最保真）；
        // 2. 同类面型（BROAD / STRIP）；3. 该朝向的第一个源面。
        // 原版栏杆每个朝向只有一个源面；这层优先级是给自定义材质包的多面模型兜底。
        for (BakedQuad candidate : sources) {
            double[][] plane = planePoints(candidate, facing);
            if (first == null) {
                first = candidate;
                firstPlane = plane;
            }
            if (containsBoth(targetPlane, plane)) {
                source = candidate;
                sourcePlane = plane;
                absolute = true;
                break;   // 已是最高档；同级取第一个
            }
            if (sameKind == null && classify(plane) == targetKind) {
                sameKind = candidate;
                sameKindPlane = plane;
            }
        }
        if (source == null) {
            if (sameKind != null) {
                source = sameKind;
                sourcePlane = sameKindPlane;
            } else {
                source = first;
                sourcePlane = firstPlane;
            }
            // 走到这里说明没有任何候选两轴都包含模板面，只能做包围盒归一化的相对映射
        }
        // 模板面整个落在源面范围内才做绝对映射：按位置取源 UV 的子区域。
        // 这同样适用于大面——下半片（y0-8）落在源面（y0-16）内，绝对映射正好取源图下半区，
        // 与旧路径在贴图布局未变时的取值一致；若改用相对映射会把整张纹理压进每半片，
        // 上下两片重复同一张图（竖纹/横杆被压扁、中缝错位）。
        // 只有跨出源面的面（如角片条带 x8-16 超出源条带 x7-9）才退回包围盒归一化相对映射。
        double[][] uvs = FaceUvMath.mapFace(targetPlane, sourcePlane, uvPoints(source), absolute);
        if (uvs == null) {
            return false;   // 源面三点共线（退化模型）：退回旧路径
        }
        float[][] cachedUvs = new float[4][2];
        for (int i = 0; i < 4; i++) {
            cachedUvs[i][0] = (float) uvs[i][0];
            cachedUvs[i][1] = (float) uvs[i][1];
        }
        Mapped mapped = new Mapped(cachedUvs, source.materialInfo().sprite());
        // 只缓存成功；失败可能是源模型尚未烘焙完成（资源重载头几帧），必须允许重试
        cache.set(index, mapped);
        write(emitter, mapped);
        return true;
    }

    /** 命中缓存后的热路径：只写 UV 与材质，不分配平面 / UV 数组。 */
    private void write(QuadEmitter emitter, Mapped mapped) {
        for (int i = 0; i < 4; i++) {
            emitter.uv(i, mapped.uvs()[i][0], mapped.uvs()[i][1]);
        }
        emitter.postMaterialBake(new Material.Baked(mapped.sprite(), translucent));
    }

    /** 模板面两个轴的包围盒是否都落在源面内（{@link FaceUvMath#mapFace} 绝对映射的前提）。 */
    private static boolean containsBoth(double[][] target, double[][] source) {
        return FaceUvMath.isSubset(min(target, 0), max(target, 0), min(source, 0), max(source, 0))
                && FaceUvMath.isSubset(min(target, 1), max(target, 1), min(source, 1), max(source, 1));
    }

    /**
     * 部件 / 朝向 → {@link PaneFaceSources} 的方向下标；角片水平面不需要源面，返回 {@code -1}。
     *
     * <p>部件下标 0-3 是下半北东南西、4-7 是上半同序；角片 8-11 为东北 / 东南 / 西南 / 西北，
     * 竖直面统一按北 / 南源模型取样（东北 / 西北 → 北，东南 / 西南 → 南），具体是源模型的哪张
     * 面仍由 quad 自己的几何朝向决定。
     */
    private static int sourceDir(int piece, Direction facing) {
        if (piece < 8) {
            return piece & 3;
        }
        if (facing == Direction.UP || facing == Direction.DOWN) {
            return -1;
        }
        return piece == 8 || piece == 11 ? PaneFaceSources.DIR_NORTH : PaneFaceSources.DIR_SOUTH;
    }

    /**
     * 按朝向取 quad 所在平面的两个轴坐标，单位换算到模型单位 0..16。
     *
     * <p>26.2 烘焙出的 {@link BakedQuad#position(int)} 是 0..1 的方块空间坐标（{@code FaceBakery}
     * 里除以 16），而 {@link FaceUvMath} 的面型阈值（6 单位）与包含判断都按 0..16 设计，
     * 所以这里统一放大 16 倍；模板面与源面用同一套换算，映射结果不受影响。
     */
    private static double[][] planePoints(BakedQuad quad, Direction facing) {
        double[][] out = new double[4][2];
        for (int i = 0; i < 4; i++) {
            var p = quad.position(i);
            out[i] = switch (facing) {
                case NORTH, SOUTH -> new double[] {p.x() * 16.0, p.y() * 16.0};
                case EAST, WEST -> new double[] {p.z() * 16.0, p.y() * 16.0};
                default -> new double[] {p.x() * 16.0, p.z() * 16.0};   // UP / DOWN
            };
        }
        return out;
    }

    /** 源面 4 顶点 UV（图集坐标，原样使用，不做归一化）。 */
    private static double[][] uvPoints(BakedQuad quad) {
        double[][] out = new double[4][2];
        for (int i = 0; i < 4; i++) {
            long packed = quad.packedUV(i);
            out[i] = new double[] {UVPair.unpackU(packed), UVPair.unpackV(packed)};
        }
        return out;
    }

    private static FaceUvMath.FaceKind classify(double[][] plane) {
        return FaceUvMath.classify(extent(plane, 0), extent(plane, 1));
    }

    private static double extent(double[][] plane, int axis) {
        return max(plane, axis) - min(plane, axis);
    }

    private static double min(double[][] plane, int axis) {
        double min = Double.POSITIVE_INFINITY;
        for (double[] point : plane) {
            min = Math.min(min, point[axis]);
        }
        return min;
    }

    private static double max(double[][] plane, int axis) {
        double max = Double.NEGATIVE_INFINITY;
        for (double[] point : plane) {
            max = Math.max(max, point[axis]);
        }
        return max;
    }

    /** 一次成功映射的成品：4 个顶点 UV（图集坐标）+ 源面材质。缓存后只读。 */
    private record Mapped(float[][] uvs, TextureAtlasSprite sprite) {
    }
}
