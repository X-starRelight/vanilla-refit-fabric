package com.tt23xrstudio.vanilla_refit_fabric.util;

import java.util.Arrays;

/**
 * 面 UV 重映射的纯数学工具（无 Minecraft 依赖，放在 main 以便 {@code src/test} 单元测试）。
 *
 * <p>用于把玻璃/栏杆模板面的顶点坐标重映射到方块原始模型面的 UV 空间：
 * 条带面且模板面落在源面范围内时用绝对映射，其余用包围盒归一化相对映射。
 * 这样任意材质包（含重绘布局的 PBR 包）下部件面都能采样到正确的纹理区域。
 *
 * <p>坐标单位为 Minecraft 模型单位 0..16；UV 为图集坐标或 0..16。
 */
public final class FaceUvMath {

    /** 面型：两轴都 &gt;= 6 单位为 {@link #BROAD}（大面），否则为 {@link #STRIP}（条带面）。 */
    public enum FaceKind {
        /** 两轴都 &gt;= 6 单位的大面。 */
        BROAD,
        /** 至少一轴 &lt; 6 单位的条带面（如 2 单位宽的栏杆/玻璃板侧面）。 */
        STRIP
    }

    /** 区间包含判断的容差（两端各放宽这么多仍算包含）。 */
    private static final double TOLERANCE = 1e-6;

    /** 归一化时视为退化的最小跨度。 */
    private static final double SPAN_EPS = 1e-6;

    /** 仿射拟合时行列式的共线判定阈值。 */
    private static final double DET_EPS = 1e-12;

    private FaceUvMath() {
    }

    /**
     * 按两轴尺寸分类面型。
     *
     * @param e1 第一轴长度（模型单位 0..16）
     * @param e2 第二轴长度
     * @return {@code min(e1, e2) >= 6.0} 时为 {@link FaceKind#BROAD}，否则 {@link FaceKind#STRIP}
     */
    public static FaceKind classify(double e1, double e2) {
        return Math.min(e1, e2) >= 6.0 ? FaceKind.BROAD : FaceKind.STRIP;
    }

    /**
     * 判断区间 {@code [lo, hi]} 是否包含于 {@code [srcLo, srcHi]}，两端各带 {@code 1e-6} 容差。
     */
    public static boolean isSubset(double lo, double hi, double srcLo, double srcHi) {
        return lo >= srcLo - TOLERANCE && hi <= srcHi + TOLERANCE;
    }

    /**
     * 用三个点对 (t0-&gt;s0, t1-&gt;s1, t2-&gt;s2) 解 2x2 仿射 {@code s = o + A*t}。
     * 返回 {@code {o.x, o.y, a00, a01, a10, a11}}，即
     * {@code s.x = o.x + a00*tx + a01*ty, s.y = o.y + a10*tx + a11*ty}。
     * 三点共线时返回 {@code null}。
     */
    public static double[] fit(double[] t0, double[] t1, double[] t2,
                               double[] s0, double[] s1, double[] s2) {
        double dx1 = t1[0] - t0[0];
        double dy1 = t1[1] - t0[1];
        double dx2 = t2[0] - t0[0];
        double dy2 = t2[1] - t0[1];
        double det = dx1 * dy2 - dx2 * dy1;
        if (Math.abs(det) < DET_EPS) {
            return null;
        }
        double sx1 = s1[0] - s0[0];
        double sy1 = s1[1] - s0[1];
        double sx2 = s2[0] - s0[0];
        double sy2 = s2[1] - s0[1];
        // A = [s1-s0, s2-s0] * inv([t1-t0, t2-t0])
        double a00 = (sx1 * dy2 - sx2 * dy1) / det;
        double a01 = (sx2 * dx1 - sx1 * dx2) / det;
        double a10 = (sy1 * dy2 - sy2 * dy1) / det;
        double a11 = (sy2 * dx1 - sy1 * dx2) / det;
        double ox = s0[0] - a00 * t0[0] - a01 * t0[1];
        double oy = s0[1] - a10 * t0[0] - a11 * t0[1];
        return new double[] {ox, oy, a00, a01, a10, a11};
    }

    /**
     * 按 min/max 把数组归一化到 0..1；跨度 {@code < 1e-6}（退化）时全填 0.5。
     */
    public static double[] normalize(double[] vals) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (double v : vals) {
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        double[] out = new double[vals.length];
        double span = max - min;
        if (span < SPAN_EPS) {
            Arrays.fill(out, 0.5);
        } else {
            for (int i = 0; i < vals.length; i++) {
                out[i] = (vals[i] - min) / span;
            }
        }
        return out;
    }

    /**
     * 把模板面 4 顶点 (target 平面坐标, 按 quad 顶点顺序) 的 UV 重映射到源面 UV 空间。
     *
     * <p>每个顶点坐标参数为长度 4、每项 {@code double[]{a,b}} 的顶点数组；同一对的两个参数
     * （如 {@code ta}/{@code tb}）携带相同的顶点数据，实现从第一参数取首分量、第二参数取次分量
     * 组成平面点：target 点 = {@code (ta[i][0], tb[i][1])}，源面点 = {@code (sa[i][0], sb[i][1])}，
     * 源 UV = {@code (su[i][0], sv[i][1])}。
     *
     * @param ta target 平面第一轴向的 4 顶点坐标（长度 4，每项 {@code double[]{a,b}}）
     * @param tb target 平面第二轴向的 4 顶点坐标（与 {@code ta} 同数据，长度 4，每项 {@code double[]{a,b}}）
     * @param sa 源面第一轴向的 4 顶点坐标（同序，长度 4，每项 {@code double[]{a,b}}）
     * @param sb 源面第二轴向的 4 顶点坐标（与 {@code sa} 同数据，长度 4，每项 {@code double[]{a,b}}）
     * @param su 源面 4 顶点的 UV（图集坐标或 0..16，长度 4，每项 {@code double[]{u,v}}）
     * @param sv 源面 4 顶点的 UV（与 {@code su} 同数据，长度 4，每项 {@code double[]{u,v}}）
     * @param absolute {@code true} = 绝对映射（直接用原始坐标拟合，要求 target 面落在源面范围内）；
     *                 {@code false} = 相对映射（双方各自按各自 min/max 归一化到 0..1 后再拟合）
     * @return 长度 4 的 {@code double[][]}，每项 {@code {u,v}}，与输入顶点同序；拟合失败（共线）返回 {@code null}
     */
    public static double[][] mapFace(double[][] ta, double[][] tb, double[][] sa, double[][] sb,
                                     double[][] su, double[][] sv, boolean absolute) {
        // 从每对参数各取一个分量，得到 6 个长度 4 的标量数组
        double[] targetA = component(ta, 0);
        double[] targetB = component(tb, 1);
        double[] sourceA = component(sa, 0);
        double[] sourceB = component(sb, 1);
        double[] u = component(su, 0);
        double[] v = component(sv, 1);

        if (absolute) {
            // 绝对映射：target 平面坐标直接拟合到源 UV（用前 3 个顶点），再在全部 4 点上求值
            double[] f = fit(point(targetA, targetB, 0), point(targetA, targetB, 1),
                    point(targetA, targetB, 2), point(u, v, 0), point(u, v, 1), point(u, v, 2));
            if (f == null) {
                return null;
            }
            double[][] out = new double[4][2];
            for (int i = 0; i < 4; i++) {
                out[i] = eval(f, point(targetA, targetB, i));
            }
            return out;
        }

        // 相对映射：6 个数组各自归一化到 0..1，源面点 -> 源 UV 拟合，再在归一化的 target 点上求值
        double[] taN = normalize(targetA);
        double[] tbN = normalize(targetB);
        double[] saN = normalize(sourceA);
        double[] sbN = normalize(sourceB);
        double[] suN = normalize(u);
        double[] svN = normalize(v);

        double[] f = fit(point(saN, sbN, 0), point(saN, sbN, 1), point(saN, sbN, 2),
                point(suN, svN, 0), point(suN, svN, 1), point(suN, svN, 2));
        if (f == null) {
            return null;
        }

        // 求值结果是归一化 UV，还原到源 UV 的原始区间
        double uMin = Arrays.stream(u).min().orElse(0);
        double uMax = Arrays.stream(u).max().orElse(0);
        double vMin = Arrays.stream(v).min().orElse(0);
        double vMax = Arrays.stream(v).max().orElse(0);
        double[][] out = new double[4][2];
        for (int i = 0; i < 4; i++) {
            double[] p = eval(f, point(taN, tbN, i));
            out[i] = new double[] {
                    p[0] * (uMax - uMin) + uMin,
                    p[1] * (vMax - vMin) + vMin};
        }
        return out;
    }

    /** 取顶点数组每项的第 {@code idx} 个分量，得到长度 4 的标量数组。 */
    private static double[] component(double[][] verts, int idx) {
        double[] out = new double[verts.length];
        for (int i = 0; i < verts.length; i++) {
            out[i] = verts[i][idx];
        }
        return out;
    }

    /** 由两个标量数组在第 {@code i} 位组成平面点。 */
    private static double[] point(double[] a, double[] b, int i) {
        return new double[] {a[i], b[i]};
    }

    /** 用 {@link #fit} 的返回值在点 {@code t} 上求仿射像。 */
    private static double[] eval(double[] f, double[] t) {
        return new double[] {
                f[0] + f[2] * t[0] + f[3] * t[1],
                f[1] + f[4] * t[0] + f[5] * t[1]};
    }
}
