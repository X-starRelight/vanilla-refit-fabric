package com.tt23xrstudio.vanilla_refit_fabric.client.model;

import com.tt23xrstudio.vanilla_refit_fabric.VanillaRefitFabric;
import com.tt23xrstudio.vanilla_refit_fabric.util.PaneCornerSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.fabricmc.fabric.api.client.model.loading.v1.ExtraModelKey;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.model.loading.v1.UnbakedExtraModel;

/**
 * 栏杆方块「原始模型」的面片源（方案 B 的数据源）：为每块 {@code *_bars} 登记
 * {@code minecraft:block/<name>_side} 与 {@code _side_alt} 两个额外模型，各烘一份原样 +
 * 一份绕 y 轴 90° 的几何，供 {@link PaneBakedModel} 把部件 quad 的 UV 重映到原始模型的
 * 对应面上——材质包（尤其 PBR 包）重画 {@code iron_bars.png} 布局后部件纹理不再被切断。
 *
 * <p>原版 blockstate 的摆法是：北 → {@code side}、东 → {@code side} + {@code "y": 90}、
 * 南 → {@code side_alt}、西 → {@code side_alt} + {@code "y": 90}，所以两个模型都要 plain 与
 * y90 两份烘焙（旋转与 UV 跟随全由原版几何烘焙器完成，同 {@link PanePieceModels}）。
 *
 * <p>只登记<b>单贴图</b>的 {@code *_bars}（铁栏杆 + 铜栏杆家族共 9 块）：玻璃板是大面/断面
 * 双贴图，继续走旧的 {@link QuadRetexture} 路径，不在这里登记。
 *
 * <p>模型 id 的存在性在资源重载的模型装载阶段查资源栈（此时资源管理器已是新的包栈），
 * 所以材质包自带的 {@code *_side} 模型会赢；打蜡栏杆（{@code waxed_*}）原版复用未打蜡的
 * 模型文件（如 {@code waxed_copper_bars} → {@code copper_bars_side}），候选不存在时去掉
 * {@code waxed_} 前缀重试。两个候选都不存在就整块方块跳过。
 *
 * <p>烘焙顺序没有保证（额外模型晚于方块模型），{@link Holder} 用 volatile 存结果：
 * {@link #faces} 在重载期间查到未登记 / 未烘好就返回 {@code null}，调用方退回旧路径。
 */
public final class PaneFaceSources {

    /**
     * 方块 id → 该方块的两个源模型载体。
     * 每次资源重载开头由 {@link #register} 清空重建。
     */
    private static final Map<Identifier, Entry> SOURCES = new ConcurrentHashMap<>();

    private PaneFaceSources() {
    }

    /** 每次资源重载开头：重新解析并登记本命名空间所有 {@code *_bars} 的源模型。 */
    public static void register(ModelLoadingPlugin.Context context) {
        SOURCES.clear();
        List<String> resolved = new ArrayList<>();
        for (Block block : BuiltInRegistries.BLOCK) {
            if (!PaneCornerSupport.isSupportedPaneBlock(block)) {
                continue;
            }
            Identifier blockId = BuiltInRegistries.BLOCK.getKey(block);
            String path = blockId.getPath();
            if (!path.endsWith("_bars")) {
                continue;   // 只有栏杆是单贴图；玻璃板走旧路径
            }
            Identifier sideId = resolveModelId(path, "_side");
            Identifier sideAltId = resolveModelId(path, "_side_alt");
            if (sideId == null && sideAltId == null) {
                continue;   // 两个候选都不存在：这块方块没有可用的源面
            }
            SOURCES.put(blockId, new Entry(
                    sideId == null ? null : addModel(context, sideId),
                    sideAltId == null ? null : addModel(context, sideAltId)));
            resolved.add(path + " -> " + shortPath(sideId) + "+" + shortPath(sideAltId));
        }
        // 常驻诊断日志：材质包自带 / 删改 *_side 模型时，先看这里登记上了没有
        VanillaRefitFabric.LOGGER.info("[原版精修/模型] PaneFaceSources: registered {} bars blocks: {}",
                SOURCES.size(), resolved);
    }

    /**
     * 取该方块某个方向的源面四边形。
     *
     * @param blockId 方块 id（{@code BuiltInRegistries.BLOCK.getKey}）
     * @param dir 0=北（side 原样）、1=东（side 转 90°）、2=南（side_alt 原样）、3=西（side_alt 转 90°）
     * @param facing 只留几何朝向等于它的 quad（用 {@link QuadFacing} 按顶点算——烘焙按 cullface
     *               分桶，不写 cullface 的面在“无剔除”桶里，{@code direction()} 认不准）
     * @return 过滤后的面；方块未登记 / 该方向源模型缺失 / 烘焙未完成 / {@code dir} 越界返回
     *         {@code null}，登记了但没有匹配面返回空表
     */
    public static List<BakedQuad> faces(Identifier blockId, int dir, Direction facing) {
        if (facing == null || dir < 0 || dir > 3) {
            return null;
        }
        Entry entry = SOURCES.get(blockId);
        if (entry == null) {
            return null;
        }
        Holder holder = dir < 2 ? entry.side() : entry.sideAlt();
        if (holder == null) {
            return null;
        }
        Baked baked = holder.value;
        if (baked == null) {
            return null;
        }
        QuadCollection collection = (dir & 1) == 0 ? baked.plain() : baked.rotated();
        if (collection == null) {
            return null;
        }
        List<BakedQuad> matched = null;
        for (BakedQuad quad : collection.getAll()) {
            if (QuadFacing.of(quad) == facing) {
                if (matched == null) {
                    matched = new ArrayList<>(4);
                }
                matched.add(quad);
            }
        }
        return matched == null ? List.of() : matched;
    }

    /** 候选模型 id：{@code minecraft:block/<path><suffix>}；打蜡栏杆的候选不存在时去掉 {@code waxed_} 前缀重试。 */
    private static Identifier resolveModelId(String path, String suffix) {
        Identifier candidate = Identifier.fromNamespaceAndPath("minecraft", "block/" + path + suffix);
        if (exists(candidate)) {
            return candidate;
        }
        if (path.startsWith("waxed_")) {
            Identifier unwaxed = Identifier.fromNamespaceAndPath("minecraft",
                    "block/" + path.substring("waxed_".length()) + suffix);
            if (exists(unwaxed)) {
                return unwaxed;
            }
        }
        return null;
    }

    /**
     * 该模型文件在当前资源栈里存不存在。
     *
     * <p>模型 id 不是资源 id：{@code minecraft:block/iron_bars_side} 对应的资源是
     * {@code assets/minecraft/models/block/iron_bars_side.json}，即资源 id
     * {@code minecraft:models/block/iron_bars_side.json}。
     */
    private static boolean exists(Identifier modelId) {
        return Minecraft.getInstance().getResourceManager()
                .getResource(modelId.withPath(path -> "models/" + path + ".json"))
                .isPresent();
    }

    /** 模型 id → 日志用的短路径（该候选不存在时记 {@code "-"}）。 */
    private static String shortPath(Identifier id) {
        return id == null ? "-" : id.getPath();
    }

    /** 登记一个额外模型并返回它的载体。 */
    private static Holder addModel(ModelLoadingPlugin.Context context, Identifier id) {
        Holder holder = new Holder(id);
        context.addModel(ExtraModelKey.<Baked>create(), holder);
        return holder;
    }

    /** 一块栏杆的两个源模型载体（某个候选不存在时对应项为 {@code null}）。 */
    private record Entry(Holder side, Holder sideAlt) {
    }

    /**
     * 一个源模型的烘焙结果：原样一份 + 绕 y 轴 90° 一份。
     *
     * <p>两个 {@link QuadCollection} 都是原版烘焙器的成品：顶点位置（模型空间 0..16）、
     * 图集 UV、sprite 都已定型，{@link PaneBakedModel} 只读不改。
     */
    private record Baked(QuadCollection plain, QuadCollection rotated) {
    }

    /** @see Baked */
    private static final class Holder implements UnbakedExtraModel<Baked> {

        private final Identifier id;
        private volatile Baked value;

        Holder(Identifier id) {
            this.id = id;
        }

        @Override
        public void resolveDependencies(Resolver resolver) {
            resolver.markDependency(id);
        }

        @Override
        public Baked bake(ModelBaker baker) {
            ResolvedModel model = baker.getModel(id);
            TextureSlots slots = model.getTopTextureSlots();
            QuadCollection plain = model.bakeTopGeometry(slots, baker, PanePieceModels.NO_ROTATION);
            QuadCollection turned = model.bakeTopGeometry(slots, baker, PanePieceModels.ROT_Y_90);
            Baked baked = new Baked(plain, turned);
            this.value = baked;
            return baked;
        }
    }
}
