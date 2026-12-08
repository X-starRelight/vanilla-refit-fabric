package com.tt23xrstudio.vanilla_refit_fabric.client.model;

import com.tt23xrstudio.vanilla_refit_fabric.util.FaceUvMath;
import com.tt23xrstudio.vanilla_refit_fabric.util.PaneCornerSupport;
import com.tt23xrstudio.vanilla_refit_fabric.util.SlabOffset;
import com.tt23xrstudio.vanilla_refit_fabric.util.SlabSupport;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.fabricmc.fabric.api.client.model.loading.v1.wrapper.WrapperBlockStateModel;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.ShadeMode;
import net.fabricmc.fabric.api.util.TriState;

/**
 * 玻璃板 / 铁栏杆的“运行时拼装”模型：一块材质只留一个模型实例，所有 8,192 个状态共用
 * （参考端 {@code PaneBakedModel} 的 26.2 FRAPI 移植）。
 *
 * <p>一块玻璃板的外观 = 12 个部件（四个方向的上下半 + 四个角上面片），全关时是原版那根棍。
 * 原版做法是给每个状态各烘一份模型，按状态展开的模型数据是内存大头；这里的 blockstate
 * 只写一个变体（指向本模组的“棍”模型），要画哪些部件全在渲染期按状态里的 12 个属性决定——
 * 所以这个包装类对整块方块只有<b>一个实例</b>。
 *
 * <p>部件几何来自 {@link PanePieceModels} 的 8 个模板；贴图逐 quad 换。单贴图目标（栏杆：
 * 大面与断面是同一张图）把 UV 重映到方块<b>原始模型</b>（{@code block/<name>_side}/{@code _side_alt}）
 * 的对应面上——材质包重画贴图布局后仍能采到正确区域；双贴图目标（玻璃板）与任何解析失败
 * 仍走旧的比例换图（{@link QuadRetexture}，与竖直台阶的 {@link RetexturedTemplateModel} 一致）。
 *
 * <p>碰撞箱那边（{@code PaneCornerSupport#adjustShape}）读的是同一份掩码，模型与形状永远一致。
 */
public final class PaneBakedModel extends WrapperBlockStateModel {

    /** 目标方块的两张贴图：侧边面即大面，顶/底面即断面（模板的 up/down 用的就是断面图）。 */
    private final TextureAtlasSprite targetPane;
    private final TextureAtlasSprite targetEdge;
    /** 破坏碎屑粒子；跟着方块自己的“棍”模型走，不跟模板走成玻璃。 */
    private final Material.Baked particle;
    /** 模型级半透明标记（玻璃板 true，栏杆 false）。 */
    private final boolean forceTranslucent;
    /** 材料标记：棍（被包装的模型）自己那份，逐 quad 铺到部件上。 */
    private final int materialFlags;
    /** 被包装方块在注册表里的 id；按它查询原始模型（{@code block/<name>_side} 等）的源面。 */
    private final Identifier blockId;
    /**
     * 单贴图目标才走“原始模型面 UV 重映”新路径：栏杆的大面与断面是同一张图（引用相等），
     * 玻璃板的大面/断面是两张不同的图。玻璃板继续走已验证的旧路径，外观不变。
     */
    private final boolean originalUv;

    private PaneBakedModel(BlockStateModel delegate, ModelSprites sprites, Identifier blockId) {
        super(delegate);
        this.blockId = blockId;
        this.targetPane = sprites.side();
        this.targetEdge = sprites.top() != null ? sprites.top() : sprites.bottom();
        this.particle = delegate.particleMaterial();
        this.forceTranslucent = particle.forceTranslucent();
        this.materialFlags = delegate.materialFlags();
        this.originalUv = sprites.side() == sprites.top() && sprites.side() == sprites.bottom();
    }

    /**
     * 造一个包装；被包装的模型里认不出大面 / 断面贴图时返回 {@code null}，
     * 调用方保持原样（降级成原版“棍”外观）。
     *
     * <p>不在这里查部件模板：模板是“额外模型”，烘焙晚于方块模型，
     * 包装发生时它们还没烘好（{@link PanePieceModels#templateSprites()} 还是 null）。
     * 模板在渲染期懒取——那时所有烘焙必然已完成。
     */
    public static PaneBakedModel create(BlockStateModel delegate, Identifier blockId) {
        ModelSprites sprites = ModelSprites.of(delegate);
        if (sprites == null || sprites.side() == null || sprites.top() == null) {
            return null;
        }
        return new PaneBakedModel(delegate, sprites, blockId);
    }

    @Override
    public void emitQuads(QuadEmitter emitter, BlockAndTintGetter level, BlockPos pos, BlockState state,
                          RandomSource random, Predicate<Direction> cullTest) {
        // 板类贴台阶位移（自研增强，与服务端 PaneCornerShapeMixin 的形状位移同源同判）：
        // 下方是下台阶 → 整体下移半格贴齐砖面；否则上方是上台阶 → 上移半格贴齐砖底。
        // 不落属性、渲染期按邻居现算，所以同一个模型实例对"贴砖的"与"不贴砖的"板都能用。
        SlabOffset offset = SlabSupport.offsetAt(level, pos);
        if (offset == SlabOffset.NONE) {
            emitPieces(emitter, level, pos, state, random, cullTest);
            return;
        }
        boolean lower = offset == SlabOffset.LOWERED;
        float shiftY = lower ? -0.5F : 0.5F;
        // 剔除救援（与 SlabbedLoweringModel/SlabbedRaisingModel 同理）：位移后原本贴着相邻方块、
        // 带 cullface 的那组面（下移 → 原 up 面；上移 → 原 down 面）不再贴合，强制放出，避免缺面。
        Direction rescue = lower ? Direction.UP : Direction.DOWN;
        emitter.pushTransform(quad -> {
            for (int i = 0; i < 4; i++) {
                quad.pos(i, quad.x(i), quad.y(i) + shiftY, quad.z(i));
            }
            if (quad.cullFace() == rescue) {
                quad.cullFace(null);
            }
            return true;
        });
        emitPieces(emitter, level, pos, state, random, dir -> dir != rescue && cullTest.test(dir));
        emitter.popTransform();
    }

    /** 按 12 个部件状态拼装 quad（原 {@link #emitQuads} 主体）。 */
    private void emitPieces(QuadEmitter emitter, BlockAndTintGetter level, BlockPos pos, BlockState state,
                            RandomSource random, Predicate<Direction> cullTest) {
        int mask = PaneCornerSupport.pieceMask(state);
        if (mask == 0) {
            // 一个部件都没启用 = 什么都没连：原版那根棍（post + 四个未连接方向的柱面）
            super.emitQuads(emitter, level, pos, state, random, cullTest);
            return;
        }
        PanePieceModels.TemplateSprites template = PanePieceModels.templateSprites();
        if (template == null) {
            // 极端兜底：模板还没烘好（正常只可能出现在资源重载的第一帧之前）
            super.emitQuads(emitter, level, pos, state, random, cullTest);
            return;
        }
        for (int piece = 0; piece < 12; piece++) {
            if ((mask & (1 << piece)) == 0) {
                continue;
            }
            List<BakedQuad> quads = PanePieceModels.pieceQuads(piece);
            if (quads == null) {
                continue;   // 模板还没烘好：这个部件先不画，比退回整块棍更接近正确外观
            }
            for (int i = 0; i < quads.size(); i++) {
                BakedQuad quad = quads.get(i);
                TextureAtlasSprite source = quad.materialInfo().sprite();
                TextureAtlasSprite target = source == template.edge() ? targetEdge : targetPane;
                // 部件模型自己不带 cullface（和参考端一致）：12 个部件都在“不剔除”桶里
                emitter.cullFace(null);
                emitter.fromBakedQuad(quad);
                // 单贴图目标（栏杆）优先按方块原始模型的面重映 UV；玻璃板与任何解析失败退回旧路径
                if (!applyOriginalUv(emitter, quad, piece)) {
                    // 26.2：模板 quad 的 UV 已是图集坐标——换图必须把 UV 从旧图区域重映到新图区域
                    // （materialBake 是“单位 UV → 图集”的映射，对图集坐标再乘一遍会飞出贴图变成纯色）
                    QuadRetexture.apply(emitter, quad, source, target, forceTranslucent);
                }
                emitter.ambientOcclusion(TriState.FALSE);
                emitter.shadeMode(ShadeMode.VANILLA);
                emitter.emit();
            }
        }
    }

    /**
     * 把模板 quad 的 UV 重映到方块原始模型（{@code block/<name>_side} / {@code _side_alt}）同朝向的面上。
     *
     * <p>只服务单贴图目标（栏杆）：原版栏杆贴图的 UV 布局是给“整面”设计的，旧路径按玻璃模板的
     * 相对区域换图，PBR 材质包重画布局后部件会采到空白 / 半截区域。这里改为直接查资源栈里实际
     * 生效的原版模型面（材质包自带模型时取包的），把源面的 UV 函数按位置映射到模板面上。
     *
     * <p>任何一环拿不到（源模型未登记 / 未烘好、该朝向没有源面、角片水平面、拟合退化）都返回
     * {@code false}，调用方退回旧的 {@link QuadRetexture} 路径；玻璃板在入口处直接返回 false。
     */
    private boolean applyOriginalUv(QuadEmitter emitter, BakedQuad quad, int piece) {
        if (!originalUv) {
            return false;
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
        // 优先同类面型（BROAD / STRIP）；没有同类就用该朝向的第一个源面
        for (BakedQuad candidate : sources) {
            double[][] plane = planePoints(candidate, facing);
            if (source == null) {
                source = candidate;
                sourcePlane = plane;
            }
            if (classify(plane) == targetKind) {
                source = candidate;
                sourcePlane = plane;
                break;
            }
        }
        // 模板面整个落在源面范围内才做绝对映射：按位置取源 UV 的子区域。
        // 这同样适用于大面——下半片（y0-8）落在源面（y0-16）内，绝对映射正好取源图下半区，
        // 与旧路径在贴图布局未变时的取值一致；若改用相对映射会把整张纹理压进每半片，
        // 上下两片重复同一张图（竖纹/横杆被压扁、中缝错位）。
        // 只有跨出源面的面（如角片条带 x8-16 超出源条带 x7-9）才退回包围盒归一化相对映射。
        boolean absolute = FaceUvMath.isSubset(min(targetPlane, 0), max(targetPlane, 0),
                        min(sourcePlane, 0), max(sourcePlane, 0))
                && FaceUvMath.isSubset(min(targetPlane, 1), max(targetPlane, 1),
                        min(sourcePlane, 1), max(sourcePlane, 1));
        double[][] uvs = FaceUvMath.mapFace(targetPlane, sourcePlane, uvPoints(source), absolute);
        if (uvs == null) {
            return false;   // 源面三点共线（退化模型）：退回旧路径
        }
        for (int i = 0; i < 4; i++) {
            emitter.uv(i, (float) uvs[i][0], (float) uvs[i][1]);
        }
        emitter.postMaterialBake(new Material.Baked(source.materialInfo().sprite(), forceTranslucent));
        return true;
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

    @Override
    public Material.Baked particleMaterial() {
        return particle;
    }

    @Override
    public Material.Baked particleMaterial(BlockAndTintGetter level, BlockPos pos, BlockState state) {
        return particle;
    }

    @Override
    public int materialFlags() {
        return materialFlags;
    }

    @Override
    public int materialFlags(BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random) {
        return materialFlags;
    }

    @Override
    public Object createGeometryKey(BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random) {
        // 一个实例服务 8,192 个状态，几何键必须带上状态才不会被块内去重复用到别的玻璃板上；
        // 显式返回“无键”最省事（部件本身也都是不剔除面，去重收益很小）
        return null;
    }
}
