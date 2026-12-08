package com.tt23xrstudio.vanilla_refit_fabric.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tt23xrstudio.vanilla_refit_fabric.util.FaceUvMath.FaceKind;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * {@link FaceUvMath} 纯数学单测：面型分类、区间包含、2x2 仿射拟合、归一化、面 UV 重映射。
 *
 * <p>这些函数把玻璃/栏杆模板面的顶点坐标重映射到方块原始模型面的 UV 空间，
 * 必须在任意资源包（含重绘布局的 PBR 包）下都得到正确 UV，故对数值精度敏感。
 *
 * <p>{@code mapFace} 的顶点参数均为长度 4、每项 {@code double[]{a,b}}（UV 为 {@code {u,v}}）的顶点数组。
 */
class FaceUvMathTest {

    private static final double EPS = 1e-9;

    // ---------------------------------------------------------------- classify

    /** 面型边界：两轴都 >= 6.0 才算 BROAD，否则 STRIP。 */
    @Test
    void classifyBoundaryAtSixUnits() {
        assertEquals(FaceKind.BROAD, FaceUvMath.classify(6.0, 6.0));
        assertEquals(FaceKind.BROAD, FaceUvMath.classify(6.0, 16.0));
        assertEquals(FaceKind.BROAD, FaceUvMath.classify(16.0, 6.0));
        assertEquals(FaceKind.STRIP, FaceUvMath.classify(5.99, 16.0));
        assertEquals(FaceKind.STRIP, FaceUvMath.classify(16.0, 5.99));
        assertEquals(FaceKind.STRIP, FaceUvMath.classify(5.99, 5.99));
        // 典型条带面（2 单位宽）
        assertEquals(FaceKind.STRIP, FaceUvMath.classify(2.0, 16.0));
    }

    // -------------------------------------------------------------- isSubset

    /** 区间包含判断带 1e-6 容差：两端各放宽 1e-6 仍算包含，超出则否。 */
    @Test
    void isSubsetHonorsTolerance() {
        assertTrue(FaceUvMath.isSubset(0, 16, 0, 16));
        assertTrue(FaceUvMath.isSubset(1, 2, 0, 16));
        // 容差内（1e-6）
        assertTrue(FaceUvMath.isSubset(-1e-7, 16 + 1e-7, 0, 16));
        // 超出容差
        assertFalse(FaceUvMath.isSubset(-1e-3, 16, 0, 16));
        assertFalse(FaceUvMath.isSubset(0, 16 + 1e-3, 0, 16));
        assertFalse(FaceUvMath.isSubset(-1, 17, 0, 16));
    }

    // ------------------------------------------------------------------- fit

    /** 已知仿射：s = o + A*t 应被精确解出（含非对角 A 与非零原点）。 */
    @Test
    void fitSolvesKnownAffine() {
        // t0=(1,2), t1=(2,2), t2=(1,4)
        double[] t0 = {1, 2};
        double[] t1 = {2, 2};
        double[] t2 = {1, 4};
        // A = [[1,2],[3,4]], o = (10,20)
        // s0 = o + A*t0 = (15,31), s1 = (16,34), s2 = (19,39)
        double[] s0 = {15, 31};
        double[] s1 = {16, 34};
        double[] s2 = {19, 39};

        double[] f = FaceUvMath.fit(t0, t1, t2, s0, s1, s2);

        assertNotNull(f);
        assertEquals(6, f.length);
        // {o.x, o.y, a00, a01, a10, a11}
        assertArrayEquals(new double[] {10, 20, 1, 2, 3, 4}, f, EPS);
    }

    /** 三点共线（行列式为 0）时拟合失败返回 null。 */
    @Test
    void fitReturnsNullOnCollinearPoints() {
        double[] t0 = {0, 0};
        double[] t1 = {1, 1};
        double[] t2 = {2, 2};
        double[] s0 = {0, 0};
        double[] s1 = {1, 1};
        double[] s2 = {2, 2};

        assertNull(FaceUvMath.fit(t0, t1, t2, s0, s1, s2));
    }

    // ------------------------------------------------------------- normalize

    /** 归一化到 0..1；跨度 < 1e-6（退化）时全填 0.5。 */
    @Test
    void normalizeScalesToUnitRange() {
        assertArrayEquals(new double[] {0, 0.5, 1}, FaceUvMath.normalize(new double[] {3, 5, 7}), EPS);
        assertArrayEquals(new double[] {1, 0, 0.5}, FaceUvMath.normalize(new double[] {10, 0, 5}), EPS);
        // 退化：跨度 < 1e-6
        assertArrayEquals(new double[] {0.5, 0.5, 0.5}, FaceUvMath.normalize(new double[] {4, 4, 4}), EPS);
        assertArrayEquals(new double[] {0.5, 0.5}, FaceUvMath.normalize(new double[] {4, 4 + 1e-9}), EPS);
    }

    // --------------------------------------------------------------- mapFace

    /**
     * 绝对映射：target 面与 source 面坐标完全一致时，应原样返回 source UV。
     *
     * <p>UV 取 u = 2a + b、v = a + 3b（仿射但非轴对齐），4 个顶点都应精确还原。
     */
    @Test
    void mapFaceAbsoluteIdentityReturnsSourceUvs() {
        // target 平面坐标（4 顶点，按 quad 顺序）
        double[][] target = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        // source 平面坐标与 target 完全一致
        double[][] source = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        // source UV：u = 2a + b, v = a + 3b
        double[][] sourceUv = {{0, 0}, {2, 1}, {3, 4}, {1, 3}};

        double[][] out = FaceUvMath.mapFace(target, source, sourceUv, true);

        assertNotNull(out);
        assertEquals(4, out.length);
        assertArrayEquals(new double[] {0, 0}, out[0], EPS);
        assertArrayEquals(new double[] {2, 1}, out[1], EPS);
        assertArrayEquals(new double[] {3, 4}, out[2], EPS);
        assertArrayEquals(new double[] {1, 3}, out[3], EPS);
    }

    /**
     * 相对映射：target 面只有 source 面一半大（且 source 不在原点）时，
     * 按包围盒归一化后应按比例映射到 source UV 区间。
     */
    @Test
    void mapFaceRelativeScalingMapsProportionally() {
        // target：单位正方形（原点）
        double[][] target = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        // source：2x2 正方形，位于 (4,4)（是 target 的两倍大且带偏移）
        double[][] source = {{4, 4}, {6, 4}, {6, 6}, {4, 6}};
        // source UV 区间 [8,16] x [8,16]
        double[][] sourceUv = {{8, 8}, {16, 8}, {16, 16}, {8, 16}};

        double[][] out = FaceUvMath.mapFace(target, source, sourceUv, false);

        assertNotNull(out);
        assertEquals(4, out.length);
        // target 各顶点在自身包围盒中的相对位置 == source 对应顶点在 source 包围盒中的相对位置
        // -> 应映射到相同的 UV
        assertArrayEquals(new double[] {8, 8}, out[0], EPS);
        assertArrayEquals(new double[] {16, 8}, out[1], EPS);
        assertArrayEquals(new double[] {16, 16}, out[2], EPS);
        assertArrayEquals(new double[] {8, 16}, out[3], EPS);
    }

    /**
     * 绝对映射回归测试：模板面严格落在源面内部时，应映射到源 UV 的子区域，而非整面复制。
     *
     * <p>场景（玻璃下半条带）：target 矩形 x7..9 × y0..8（下半），source 矩形 x7..9 × y0..16（全高）。
     * 顶点顺序统一为 左下、右下、右上、左上（y 向下时的 quad 顺序）：
     * source = (7,0) (9,0) (9,16) (7,16)；target = (7,0) (9,0) (9,8) (7,8)。
     * sourceUv = u8..16 × v0..16。
     *
     * <p>绝对映射 = 源面 UV 函数在模板面位置求值 -> 下半子区域 v0..8；
     * 相对映射 = 按包围盒归一化，target 高度只有 source 一半 -> 拉伸到整个 v0..16。
     * 两者必须不同，且绝对结果不能是 sourceUv 的原样复制。
     */
    @Test
    void mapFaceAbsoluteMapsToSubRegionInsideSource() {
        double[][] target = {{7, 0}, {9, 0}, {9, 8}, {7, 8}};
        double[][] source = {{7, 0}, {9, 0}, {9, 16}, {7, 16}};
        double[][] sourceUv = {{8, 0}, {16, 0}, {16, 16}, {8, 16}};

        double[][] abs = FaceUvMath.mapFace(target, source, sourceUv, true);
        double[][] rel = FaceUvMath.mapFace(target, source, sourceUv, false);

        assertNotNull(abs);
        assertNotNull(rel);
        // 绝对：下半条带 -> 源 UV 的下半 v0..8（不是 sourceUv 整面复制）
        assertArrayEquals(new double[] {8, 0}, abs[0], EPS);
        assertArrayEquals(new double[] {16, 0}, abs[1], EPS);
        assertArrayEquals(new double[] {16, 8}, abs[2], EPS);
        assertArrayEquals(new double[] {8, 8}, abs[3], EPS);
        // 相对：归一化后 target 高度一半拉伸到 source 全高 -> 整个源 UV v0..16
        assertArrayEquals(new double[] {8, 0}, rel[0], EPS);
        assertArrayEquals(new double[] {16, 0}, rel[1], EPS);
        assertArrayEquals(new double[] {16, 16}, rel[2], EPS);
        assertArrayEquals(new double[] {8, 16}, rel[3], EPS);
        // 两种模式在此场景下必须给出不同结果
        assertFalse(Arrays.deepEquals(abs, rel));
    }

    /** source 三点共线（退化输入）时拟合失败，绝对映射应返回 null。 */
    @Test
    void mapFaceReturnsNullOnDegenerateInput() {
        // source 三点共线：(0,0) (1,1) (2,2)
        double[][] target = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
        double[][] source = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
        double[][] sourceUv = {{0, 0}, {4, 4}, {8, 8}, {12, 12}};

        assertNull(FaceUvMath.mapFace(target, source, sourceUv, true));
    }

    /** source 平面三点共线（相对映射的拟合源退化）时返回 null。 */
    @Test
    void mapFaceRelativeReturnsNullOnCollinearSource() {
        double[][] target = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        double[][] source = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
        double[][] sourceUv = {{0, 0}, {4, 4}, {8, 8}, {12, 12}};

        assertNull(FaceUvMath.mapFace(target, source, sourceUv, false));
    }
}
