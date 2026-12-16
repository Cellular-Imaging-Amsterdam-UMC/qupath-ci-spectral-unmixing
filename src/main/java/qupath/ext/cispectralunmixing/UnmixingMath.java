/*
 * Adapted from Spectral Unmixing by Fabrizio Musacchio (GPL-3.0-or-later).
 * See THIRD_PARTY.md for the upstream version, attribution, and changes.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package qupath.ext.cispectralunmixing;

import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

final class UnmixingMath {
    private static final int BINS = 32;
    private static final double EPSILON = 1e-10;
    private static final double MIN_UPDATE = 1e-4;
    private static final double MIN_MI_GAIN = 1e-3;

    private UnmixingMath() {}

    static double percentile(double[] values, double percent) {
        var sorted = values.clone();
        Arrays.sort(sorted);
        double position=(sorted.length-1)*percent/100;
        int low=(int)position;
        return sorted[low]+(position-low)*(sorted[(int)Math.ceil(position)]-sorted[low]);
    }

    // M(y - b) + b (or omit the final b). Compute the affine intercept once per image.
    static double[] intercept(double[][] matrix,double[] background,boolean remove) {
        double[] bias=new double[background.length];
        for (int c=0;c<bias.length;c++) {
            double value=remove ? 0 : background[c];
            for (int i=0;i<background.length;i++) value-=matrix[c][i]*background[i];
            bias[c]=value;
        }
        return bias;
    }

    static double[][] identity(int channels) {
        var matrix = new double[channels][channels];
        for (int c = 0; c < channels; c++)
            matrix[c][c] = 1;
        return matrix;
    }

    static double[][] linear(int channels, int source, int target, double forward, double reverse) {
        double determinant = 1 - forward * reverse;
        if (!Double.isFinite(determinant) || determinant < 1e-6)
            throw new IllegalArgumentException("The two coefficients produce a singular or unstable mixing matrix.");
        var matrix = identity(channels);
        matrix[source][source] = 1 / determinant;
        matrix[target][target] = 1 / determinant;
        matrix[source][target] = -reverse / determinant;
        matrix[target][source] = -forward / determinant;
        return matrix;
    }

    /** The bounded zero-correlation solution is the least-squares slope with an intercept. */
    static double correlationAlpha(double[] source, double[] target, double limit) {
        double sourceMean = Arrays.stream(source).average().orElseThrow();
        double targetMean = Arrays.stream(target).average().orElseThrow();
        double variance = 0;
        double covariance = 0;
        for (int i = 0; i < source.length; i++) {
            double centered = source[i] - sourceMean;
            variance += centered * centered;
            covariance += centered * (target[i] - targetMean);
        }
        if (variance == 0)
            throw new IllegalArgumentException("The source channel has no intensity variation in the fitting area.");
        return Math.clamp(covariance / variance, 0, limit);
    }

    /**
     * Apply pairwise subtraction to the current samples and to the same rows of an identity
     * matrix. The resulting matrix replays the fitted transform on the original intensities.
     */
    static Fit picasso(double[][] samples, int[] channels, int totalChannels, double limit, int iterations,
                       BooleanSupplier cancelled, IntConsumer onSweep) {
        var current = new double[samples.length][];
        for (int c = 0; c < samples.length; c++)
            current[c] = samples[c].clone();
        var matrix = identity(totalChannels);
        int sweeps = 0;
        for (int iteration = 0; iteration < iterations; iteration++) {
            double largest = 0;
            for (int target = 0; target < channels.length; target++) {
                for (int source = 0; source < channels.length; source++) {
                    if (source == target)
                        continue;
                    CISpectralUnmixing.checkCancelled(cancelled);
                    double alpha = new MutualInformation(current[source], current[target]).estimate(limit, cancelled);
                    if (alpha <= MIN_UPDATE)
                        continue;
                    largest = Math.max(largest, alpha);
                    subtract(current[target], current[source], alpha);
                    subtract(matrix[channels[target]], matrix[channels[source]], alpha);
                }
            }
            sweeps++;
            onSweep.accept(sweeps);
            if (largest <= MIN_UPDATE)
                break;
        }
        return new Fit(matrix, sweeps);
    }

    private static void subtract(double[] target, double[] source, double alpha) {
        for (int i = 0; i < target.length; i++)
            target[i] -= alpha * source[i];
    }

    record Fit(double[][] matrix, int sweeps) {}

    private static final class MutualInformation {
        private final double[] source, target;
        private final int[] sourceBin;
        private final int[] sourceCounts = new int[BINS], targetCounts = new int[BINS];
        private final int[] jointCounts = new int[BINS * BINS];
        private final double originalNegative;
        private final double originalPositive;
        private final boolean variable;

        MutualInformation(double[] source, double[] target) {
            this.source = source;
            this.target = target;
            sourceBin = new int[source.length];
            double minSource = Double.POSITIVE_INFINITY;
            double maxSource = Double.NEGATIVE_INFINITY;
            double minTarget = Double.POSITIVE_INFINITY;
            double maxTarget = Double.NEGATIVE_INFINITY;
            double negative = 0;
            double positive = 0;
            for (int i = 0; i < source.length; i++) {
                minSource = Math.min(minSource, source[i]);
                maxSource = Math.max(maxSource, source[i]);
                minTarget = Math.min(minTarget, target[i]);
                maxTarget = Math.max(maxTarget, target[i]);
                negative -= Math.min(0, target[i]);
                positive += Math.max(0, target[i]);
            }
            originalNegative = negative;
            originalPositive = positive;
            variable = minSource < maxSource && minTarget < maxTarget && positive > 0;
            if (variable) {
                double scale = BINS / (maxSource - minSource);
                for (int i = 0; i < source.length; i++) {
                    sourceBin[i] = bin(source[i], minSource, scale);
                    sourceCounts[sourceBin[i]]++;
                }
            }
        }

        double estimate(double limit, BooleanSupplier cancelled) {
            if (!variable)
                return 0;
            double baseline = score(0);
            double best = baseline;
            double alpha = 0;
            double low = 0;
            double high = limit;
            // A coarse grid followed by two local refinements tolerates a discontinuous histogram objective.
            for (int pass = 0; pass < 3; pass++) {
                int steps = pass == 0 ? 20 : 8;
                double step = (high - low) / steps;
                for (int i = 0; i <= steps; i++) {
                    CISpectralUnmixing.checkCancelled(cancelled);
                    double candidate = low + i * step;
                    double mi = score(candidate);
                    if (mi < best - EPSILON || (Math.abs(mi - best) <= EPSILON && candidate < alpha)) {
                        best = mi;
                        alpha = candidate;
                    }
                }
                low = Math.max(0, alpha - step);
                high = Math.min(limit, alpha + step);
            }
            return baseline - best >= MIN_MI_GAIN ? alpha : 0;
        }

        private double score(double alpha) {
            double min = Double.POSITIVE_INFINITY;
            double max = Double.NEGATIVE_INFINITY;
            double negative = 0;
            double positive = 0;
            for (int i = 0; i < source.length; i++) {
                double value = target[i] - alpha * source[i];
                min = Math.min(min, value);
                max = Math.max(max, value);
                negative -= Math.min(0, value);
                positive += Math.max(0, value);
            }
            // Suppress degenerate candidates that erase a channel or create predominantly negative signal.
            if (max == min || positive < originalPositive * 0.05
                    || negative > originalNegative + originalPositive * 0.10)
                return Double.POSITIVE_INFINITY;
            Arrays.fill(jointCounts, 0);
            Arrays.fill(targetCounts, 0);
            double scale = BINS / (max - min);
            for (int i = 0; i < source.length; i++) {
                int y = bin(target[i] - alpha * source[i], min, scale);
                jointCounts[sourceBin[i] * BINS + y]++;
                targetCounts[y]++;
            }
            double mi = 0;
            for (int x = 0; x < BINS; x++) {
                for (int y = 0; y < BINS; y++) {
                    int count = jointCounts[x * BINS + y];
                    if (count > 0)
                        mi += count * Math.log((double) count * source.length / ((double) sourceCounts[x] * targetCounts[y]));
                }
            }
            return mi / source.length;
        }

        private static int bin(double value, double min, double scale) {
            return Math.min((int) ((value - min) * scale), BINS - 1);
        }
    }
}
