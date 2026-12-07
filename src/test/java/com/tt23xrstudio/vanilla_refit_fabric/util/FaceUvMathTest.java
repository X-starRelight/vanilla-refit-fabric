package com.tt23xrstudio.vanilla_refit_fabric.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tt23xrstudio.vanilla_refit_fabric.util.FaceUvMath.FaceKind;
import org.junit.jupiter.api.Test;

/**
 * {@link FaceUvMath} 纯数学单测：面型分类、区间包含、2x2 仿射拟合、归一化、面 UV 重映射。
 *
 * <p>这些函数把玻璃/栏杆模板面的顶点坐标重映射到方块原始模型面的 UV 空间，
 * 必须在任意资源包（含重绘布局的 PBR 包）下都得到正确 UV，故对数值精度敏感。
 *
 * <p>{@code mapFace} 的每个顶点坐标参数均为长度 4、每项 {@code double[]{a,b}} 的顶点数组，
 * 同一对的两个参数携带相同的顶点数据（实现从第一参数取首分量、第二参数取次分量组成点）。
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
        // target 平面坐标（4 顶点，按 quad 顺序；ta/tb 携带相同的 {a,b} 顶点数据）
        double[][] ta = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        double[][] tb = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        // source 平面坐标与 target 完全一致
        double[][] sa = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        double[][] sb = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        // source UV：u = 2a + b, v = a + 3b（su/sv 携带相同的 {u,v} 顶点数据）
        double[][] su = {{0, 0}, {2, 1}, {3, 4}, {1, 3}};
        double[][] sv = {{0, 0}, {2, 1}, {3, 4}, {1, 3}};

        double[][] out = FaceUvMath.mapFace(ta, tb, sa, sb, su, sv, true);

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
        double[][] ta = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        double[][] tb = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        // source：2x2 正方形，位于 (4,4)（是 target 的两倍大且带偏移）
        double[][] sa = {{4, 4}, {6, 4}, {6, 6}, {4, 6}};
        double[][] sb = {{4, 4}, {6, 4}, {6, 6}, {4, 6}};
        // source UV 区间 [8,16] x [8,16]
        double[][] su = {{8, 8}, {16, 8}, {16, 16}, {8, 16}};
        double[][] sv = {{8, 8}, {16, 8}, {16, 16}, {8, 16}};

        double[][] out = FaceUvMath.mapFace(ta, tb, sa, sb, su, sv, false);

        assertNotNull(out);
        assertEquals(4, out.length);
        // target 各顶点在自身包围盒中的相对位置 == source 对应顶点在 source 包围盒中的相对位置
        // -> 应映射到相同的 UV
        assertArrayEquals(new double[] {8, 8}, out[0], EPS);
        assertArrayEquals(new double[] {16, 8}, out[1], EPS);
        assertArrayEquals(new double[] {16, 16}, out[2], EPS);
        assertArrayEquals(new double[] {8, 16}, out[3], EPS);
    }

    /** target 三点共线（退化输入）时拟合失败，绝对映射应返回 null。 */
    @Test
    void mapFaceReturnsNullOnDegenerateInput() {
        // 三点共线：(0,0) (1,1) (2,2)
        double[][] ta = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
        double[][] tb = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
        double[][] sa = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
        double[][] sb = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
        double[][] su = {{0, 0}, {4, 4}, {8, 8}, {12, 12}};
        double[][] sv = {{0, 0}, {4, 4}, {8, 8}, {12, 12}};

        assertNull(FaceUvMath.mapFace(ta, tb, sa, sb, su, sv, true));
    }

    /** source 平面三点共线（相对映射的拟合源退化）时返回 null。 */
    @Test
    void mapFaceRelativeReturnsNullOnCollinearSource() {
        double[][] ta = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        double[][] tb = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        double[][] sa = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
        double[][] sb = {{0, 0}, {1, 1}, {2, 2}, {3, 3}};
        double[][] su = {{0, 0}, {4, 4}, {8, 8}, {12, 12}};
        double[][] sv = {{0, 0}, {4, 4}, {8, 8}, {12, 12}};

        assertNull(FaceUvMath.mapFace(ta, tb, sa, sb, su, sv, false));
    }
}
