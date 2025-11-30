// file: GeneticPainterApp.java

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * GeneticPainterApp
 *
 * Single-file Java implementation of a "genetic artist" that approximates
 * a target image by adding semi-transparent strokes. Each stroke is optimized
 * by a genetic algorithm (implemented from scratch in this file).
 *
 * Usage example:
 *
 *   javac GeneticPainterApp.java
 *   java GeneticPainterApp \
 *       --target input1.jpg \
 *       --strokes strokes/ \
 *       --config high_quality.toml \
 *       --iterations 500 \
 *       --runs 3 \
 *       --output-prefix NameSurnameOutput1 \
 *       --verbose \
 *       --log-fitness
 *
 * This will produce up to 3 * 5 = 15 output images:
 *   NameSurnameOutput1_1_1.jpg ... NameSurnameOutput1_3_5.jpg
 * where:
 *   - second number is run index (1..runs)
 *   - third number is best image index within that run (1..5).
 */
public class Main {

    // -------------------------------------------------------------------------
    // main
    // -------------------------------------------------------------------------

    public static void main(String[] args) {
        try {
            CliArguments cli = CliArguments.parse(args);

            if (cli == null) {
                printUsage();
                return;
            }

            if (cli.verbose) {
                System.out.println("=== GeneticPainterApp ===");
                System.out.println("Target:         " + cli.targetFile.getAbsolutePath());
                System.out.println("Strokes dir:    " + cli.strokesDir.getAbsolutePath());
                System.out.println("Config file:    " + (cli.configFile != null ? cli.configFile.getAbsolutePath() : "<default>"));
                System.out.println("Canvas file:    " + (cli.canvasFile != null ? cli.canvasFile.getAbsolutePath() : "<white>"));
                System.out.println("Iterations:     " + cli.iterations);
                System.out.println("Runs:           " + cli.runs);
                System.out.println("Output prefix:  " + cli.outputPrefix);
                System.out.println("Log fitness:    " + cli.logFitness);
            }

            // Load GA configuration
            GAConfig gaConfig;
            if (cli.configFile != null) {
                gaConfig = GAConfig.loadFromToml(cli.configFile.toPath());
            } else {
                gaConfig = GAConfig.defaultConfig();
                if (cli.verbose) {
                    System.out.println("Using default GAConfig: " + gaConfig);
                }
            }

            // Load target image
            BufferedImage target = ImageUtils.loadColorImage(cli.targetFile);

            // Load or create initial canvas
            BufferedImage initialCanvas;
            if (cli.canvasFile != null) {
                initialCanvas = ImageUtils.loadColorImage(cli.canvasFile);
                if (initialCanvas.getWidth() != target.getWidth()
                        && initialCanvas.getHeight() != target.getHeight()) {
                    throw new GeneticPainterException("Canvas and target must have the same resolution.");
                }
            } else {
                initialCanvas = ImageUtils.solidColorLike(
                        target.getWidth(),
                        target.getHeight(),
                        Color.WHITE
                );
            }

            // Load stroke masks
            List<BufferedImage> strokes = StrokeLibrary.loadStrokes(cli.strokesDir);

            Random random = new Random();

            // Multiple independent runs (the assignment requires 3 runs per input image)
            for (int runIndex = 1; runIndex <= cli.runs; runIndex++) {
                if (cli.verbose) {
                    System.out.println();
                    System.out.println("=== Run " + runIndex + " / " + cli.runs + " ===");
                }

                // Copy initial canvas for this run
                BufferedImage canvas = ImageUtils.copyImage(initialCanvas);

                GeneticPainterCore painter = new GeneticPainterCore(
                        target,
                        canvas,
                        strokes,
                        gaConfig,
                        random
                );

                List<CanvasSnapshot> bestSnapshots = new ArrayList<>();
                PrintWriter fitnessLogWriter = null;

                try {
                    if (cli.logFitness) {
                        String logFileName = cli.outputPrefix + "_run" + runIndex + "_fitness.csv";
                        fitnessLogWriter = new PrintWriter(Files.newBufferedWriter(Path.of(logFileName)));
                        // strokeIndex;generation;bestFitness;meanFitness
                        fitnessLogWriter.println("strokeIndex;generation;bestFitness;meanFitness");
                    }

                    for (int strokeIndex = 1; strokeIndex <= cli.iterations; strokeIndex++) {
                        StrokeGARunResult result =
                                painter.drawStroke(fitnessLogWriter, strokeIndex, cli.verbose);

                        double canvasFitness = result.canvasFitnessAfterStroke;
                        BufferedImage snapshotImage = painter.getCanvasCopy();

                        addSnapshotIfBetter(
                                bestSnapshots,
                                snapshotImage,
                                canvasFitness,
                                strokeIndex,
                                CanvasSnapshot.MAX_BEST_SNAPSHOTS
                        );

                        if (cli.verbose && strokeIndex % 10 == 0) {
                            System.out.printf(Locale.US,
                                    "Progress: stroke %d / %d, current canvas fitness = %.6f%n",
                                    strokeIndex,
                                    cli.iterations,
                                    canvasFitness
                            );
                        }
                    }

                } finally {
                    if (fitnessLogWriter != null) {
                        fitnessLogWriter.flush();
                        fitnessLogWriter.close();
                    }
                }

                // Sort best snapshots by fitness descending
                bestSnapshots.sort(Comparator.comparingDouble((CanvasSnapshot s) -> s.fitness).reversed());

                int saved = 0;
                for (int i = 0; i < bestSnapshots.size()
                        && i < CanvasSnapshot.MAX_BEST_SNAPSHOTS; i++) {
                    CanvasSnapshot snap = bestSnapshots.get(i);
                    String fileName = cli.outputPrefix + "_" + runIndex + "_" + (i + 1) + ".jpg";
                    File outFile = new File(fileName);
                    ImageIO.write(snap.image, "jpg", outFile);
                    saved++;

                    if (cli.verbose) {
                        System.out.printf(Locale.US,
                                "Saved %s (fitness = %.6f, strokeIndex = %d)%n",
                                fileName,
                                snap.fitness,
                                snap.strokeIndex
                        );
                    }
                }

                if (cli.verbose) {
                    System.out.println("Run " + runIndex + " finished, saved " + saved + " best images.");
                }
            }

            if (cli.verbose) {
                System.out.println();
                System.out.println("All runs finished successfully.");
            }

        } catch (GeneticPainterException e) {
            System.err.println("GeneticPainter error: " + e.getMessage());
            e.printStackTrace();
        } catch (IOException e) {
            System.err.println("I/O error: " + e.getMessage());
            e.printStackTrace();
        } catch (Exception e) {
            System.err.println("Unexpected error: " + e.getMessage());
            e.printStackTrace();
        }
    }

    // -------------------------------------------------------------------------
    // Helper: add snapshot to best list (top-K)
    // -------------------------------------------------------------------------

    /**
     * Keeps only the top-K canvas snapshots with the highest fitness.
     * Copies the image to avoid later modifications.
     */
    private static void addSnapshotIfBetter(List<CanvasSnapshot> list,
                                            BufferedImage canvas,
                                            double fitness,
                                            int strokeIndex,
                                            int maxSnapshots) {
        if (maxSnapshots <= 0) {
            return;
        }

        if (list.size() < maxSnapshots) {
            list.add(new CanvasSnapshot(ImageUtils.copyImage(canvas), fitness, strokeIndex));
            return;
        }

        // Find worst snapshot
        int worstIdx = 0;
        double worstFitness = list.get(0).fitness;
        for (int i = 1; i < list.size(); i++) {
            if (list.get(i).fitness < worstFitness) {
                worstFitness = list.get(i).fitness;
                worstIdx = i;
            }
        }

        if (fitness > worstFitness) {
            list.set(worstIdx, new CanvasSnapshot(ImageUtils.copyImage(canvas), fitness, strokeIndex));
        }
    }

    // -------------------------------------------------------------------------
    // Usage
    // -------------------------------------------------------------------------

    private static void printUsage() {
        System.out.println("Usage:");
        System.out.println("  java GeneticPainterApp \\");
        System.out.println("    --target <targetImage> \\");
        System.out.println("    --strokes <strokesDir> \\");
        System.out.println("    --config <configToml> \\");
        System.out.println("    --iterations <numStrokes> \\");
        System.out.println("    --runs <numRuns> \\");
        System.out.println("    --output-prefix <baseName> \\");
        System.out.println("    [--canvas <canvasImage>] \\");
        System.out.println("    [--verbose] \\");
        System.out.println("    [--log-fitness]");
        System.out.println();
        System.out.println("Example:");
        System.out.println("  java GeneticPainterApp --target input1.jpg --strokes strokes --config high_quality.toml \\");
        System.out.println("       --iterations 500 --runs 3 --output-prefix NameSurnameOutput1 --verbose --log-fitness");
    }

    // -------------------------------------------------------------------------
    // CLI arguments
    // -------------------------------------------------------------------------

    /**
     * Simple manual command-line parser.
     *
     * Supports long options:
     *  --target <file>
     *  --strokes <dir>
     *  --config <file>
     *  --canvas <file>
     *  --iterations <int>
     *  --runs <int>
     *  --output-prefix <string>
     *  --verbose
     *  --log-fitness
     *
     * Short aliases:
     *  -t == --target
     *  -s == --strokes
     *  -c == --config
     *  -i == --iterations
     *  -o == --output-prefix
     */
    static final class CliArguments {
        final File targetFile;
        final File strokesDir;
        final File configFile;
        final File canvasFile;
        final int iterations;
        final int runs;
        final String outputPrefix;
        final boolean verbose;
        final boolean logFitness;

        private CliArguments(File targetFile,
                             File strokesDir,
                             File configFile,
                             File canvasFile,
                             int iterations,
                             int runs,
                             String outputPrefix,
                             boolean verbose,
                             boolean logFitness) {
            this.targetFile = targetFile;
            this.strokesDir = strokesDir;
            this.configFile = configFile;
            this.canvasFile = canvasFile;
            this.iterations = iterations;
            this.runs = runs;
            this.outputPrefix = outputPrefix;
            this.verbose = verbose;
            this.logFitness = logFitness;
        }

        static CliArguments parse(String[] args) {
            if (args == null || args.length == 0) {
                return null;
            }

            Map<String, String> values = new HashMap<>();
            boolean verbose = false;
            boolean logFitness = false;

            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--target":
                    case "-t":
                        values.put("target", nextValue(args, ++i, "--target"));
                        break;
                    case "--strokes":
                    case "-s":
                        values.put("strokes", nextValue(args, ++i, "--strokes"));
                        break;
                    case "--config":
                    case "-c":
                        values.put("config", nextValue(args, ++i, "--config"));
                        break;
                    case "--canvas":
                        values.put("canvas", nextValue(args, ++i, "--canvas"));
                        break;
                    case "--iterations":
                    case "-i":
                        values.put("iterations", nextValue(args, ++i, "--iterations"));
                        break;
                    case "--runs":
                        values.put("runs", nextValue(args, ++i, "--runs"));
                        break;
                    case "--output-prefix":
                    case "-o":
                        values.put("outputPrefix", nextValue(args, ++i, "--output-prefix"));
                        break;
                    case "--verbose":
                    case "-v":
                        verbose = true;
                        break;
                    case "--log-fitness":
                        logFitness = true;
                        break;
                    default:
                        System.err.println("Unknown argument: " + arg);
                        return null;
                }
            }

            String targetPath = values.get("target");
            String strokesPath = values.get("strokes");
            String configPath = values.get("config");
            String canvasPath = values.get("canvas");
            String iterationsStr = values.get("iterations");
            String runsStr = values.get("runs");
            String outputPrefix = values.get("outputPrefix");

            if (targetPath == null || strokesPath == null || iterationsStr == null || outputPrefix == null) {
                System.err.println("Missing required arguments.");
                return null;
            }

            File targetFile = new File(targetPath);
            if (!targetFile.isFile()) {
                throw new GeneticPainterException("Unable to locate target image file: " + targetFile);
            }

            File strokesDir = new File(strokesPath);
            if (!strokesDir.isDirectory()) {
                throw new GeneticPainterException("Unable to locate strokes directory: " + strokesDir);
            }

            File configFile = null;
            if (configPath != null) {
                configFile = new File(configPath);
                if (!configFile.isFile()) {
                    throw new GeneticPainterException("Unable to locate config file: " + configFile);
                }
            }

            File canvasFile = null;
            if (canvasPath != null) {
                canvasFile = new File(canvasPath);
                if (!canvasFile.isFile()) {
                    throw new GeneticPainterException("Unable to locate canvas file: " + canvasFile);
                }
            }

            int iterations = parsePositiveInt(iterationsStr, "iterations");
            int runs = runsStr != null ? parsePositiveInt(runsStr, "runs") : 3; // default 3 as in assignment

            if (outputPrefix.isEmpty()) {
                throw new GeneticPainterException("output-prefix must not be empty.");
            }

            return new CliArguments(
                    targetFile,
                    strokesDir,
                    configFile,
                    canvasFile,
                    iterations,
                    runs,
                    outputPrefix,
                    verbose,
                    logFitness
            );
        }

        private static String nextValue(String[] args, int index, String opt) {
            if (index >= args.length) {
                throw new GeneticPainterException("Missing value for option " + opt);
            }
            return args[index];
        }

        private static int parsePositiveInt(String s, String name) {
            try {
                int value = Integer.parseInt(s.trim());
                if (value <= 0) {
                    throw new GeneticPainterException(name + " must be positive, got: " + value);
                }
                return value;
            } catch (NumberFormatException e) {
                throw new GeneticPainterException("Invalid integer for " + name + ": " + s);
            }
        }
    }

    // -------------------------------------------------------------------------
    // GA configuration
    // -------------------------------------------------------------------------

    /**
     * GA configuration: number of generations, population size, elitism, mutation probability.
     */
    static final class GAConfig {
        final int generations;
        final int populationSize;
        final int keepElitism;
        final double mutationProbability;

        GAConfig(int generations, int populationSize, int keepElitism, double mutationProbability) {
            if (generations <= 0) {
                throw new ConfigException("generations must be > 0");
            }
            if (populationSize <= 0) {
                throw new ConfigException("population_size must be > 0");
            }
            if (keepElitism < 0) {
                throw new ConfigException("keep_elitism must be >= 0");
            }
            if (keepElitism >= populationSize) {
                throw new ConfigException("keep_elitism must be < population_size");
            }
            if (mutationProbability < 0.0 || mutationProbability > 1.0) {
                throw new ConfigException("mutation_probability must be in [0.0, 1.0]");
            }

            this.generations = generations;
            this.populationSize = populationSize;
            this.keepElitism = keepElitism;
            this.mutationProbability = mutationProbability;
        }

        static GAConfig defaultConfig() {
            // Reasonable defaults (can be changed if needed)
            return new GAConfig(
                    1,  // generations
                    32,  // population size
                    2,   // keepElitism
                    0.3  // mutationProbability
            );
        }

        /**
         * Minimal TOML parser for config files of the form:
         *
         * [genetic_algorithm]
         * generations = 32
         * population_size = 32
         * keep_elitism = 2
         * mutation_probability = 0.3
         */
        static GAConfig loadFromToml(Path path) {
            try {
                List<String> lines = Files.readAllLines(path);
                boolean inSection = false;

                Integer generations = null;
                Integer populationSize = null;
                Integer keepElitism = null;
                Double mutationProbability = null;

                for (String rawLine : lines) {
                    String line = rawLine.trim();
                    if (line.isEmpty()) {
                        continue;
                    }

                    // Comments
                    if (line.startsWith("#") || line.startsWith("//")) {
                        continue;
                    }

                    if (line.startsWith("[") && line.endsWith("]")) {
                        String sectionName = line.substring(1, line.length() - 1).trim().toLowerCase(Locale.ROOT);
                        inSection = "genetic_algorithm".equals(sectionName);
                        continue;
                    }

                    if (!inSection) {
                        continue;
                    }

                    int eqIndex = line.indexOf('=');
                    if (eqIndex <= 0 || eqIndex >= line.length() - 1) {
                        continue;
                    }

                    String key = line.substring(0, eqIndex).trim().toLowerCase(Locale.ROOT);
                    String valuePart = line.substring(eqIndex + 1).trim();

                    // Remove inline comments
                    int hashIndex = valuePart.indexOf('#');
                    if (hashIndex >= 0) {
                        valuePart = valuePart.substring(0, hashIndex).trim();
                    }
                    int slashIndex = valuePart.indexOf("//");
                    if (slashIndex >= 0) {
                        valuePart = valuePart.substring(0, slashIndex).trim();
                    }

                    // Remove quotes if present
                    if ((valuePart.startsWith("\"") && valuePart.endsWith("\""))
                            || (valuePart.startsWith("'") && valuePart.endsWith("'"))) {
                        valuePart = valuePart.substring(1, valuePart.length() - 1);
                    }

                    try {
                        switch (key) {
                            case "generations":
                                generations = Integer.parseInt(valuePart);
                                break;
                            case "population_size":
                                populationSize = Integer.parseInt(valuePart);
                                break;
                            case "keep_elitism":
                                keepElitism = Integer.parseInt(valuePart);
                                break;
                            case "mutation_probability":
                                mutationProbability = Double.parseDouble(valuePart);
                                break;
                            default:
                                // ignore unknown keys
                                break;
                        }
                    } catch (NumberFormatException e) {
                        throw new ConfigException("Invalid number format for " + key + ": " + valuePart);
                    }
                }

                if (generations == null ||
                        populationSize == null ||
                        keepElitism == null ||
                        mutationProbability == null) {
                    throw new ConfigException("Missing fields in config file " + path);
                }

                return new GAConfig(generations, populationSize, keepElitism, mutationProbability);

            } catch (IOException e) {
                throw new ConfigException("Failed to read config file " + path + ": " + e.getMessage());
            }
        }

        @Override
        public String toString() {
            return "GAConfig{" +
                    "generations=" + generations +
                    ", populationSize=" + populationSize +
                    ", keepElitism=" + keepElitism +
                    ", mutationProbability=" + mutationProbability +
                    '}';
        }
    }

    // -------------------------------------------------------------------------
    // Stroke gene representation
    // -------------------------------------------------------------------------

    /**
     * Represents a single stroke in the genome: which mask to use and how to place it.
     */
    static final class StrokeGene {
        int strokeIndex;
        int x;
        int y;
        double scale;
        double angle;

        StrokeGene(int strokeIndex, int x, int y, double scale, double angle) {
            this.strokeIndex = strokeIndex;
            this.x = x;
            this.y = y;
            this.scale = scale;
            this.angle = angle;
        }

        StrokeGene copy() {
            return new StrokeGene(strokeIndex, x, y, scale, angle);
        }

        String toShortString() {
            return String.format(Locale.US,
                    "[type=%d, x=%d, y=%d, scale=%.3f, angle=%.1f]",
                    strokeIndex, x, y, scale, angle);
        }
    }

    // -------------------------------------------------------------------------
    // GA run result for a single stroke
    // -------------------------------------------------------------------------

    /**
     * Result of running the genetic algorithm for a single stroke optimization.
     */
    static final class StrokeGARunResult {
        StrokeGene bestGene;
        BufferedImage bestImage;
        double bestFitness;
        double canvasFitnessAfterStroke;
        double[] bestFitnessHistory;
        double[] meanFitnessHistory;
    }

    // -------------------------------------------------------------------------
    // Snapshot of canvas
    // -------------------------------------------------------------------------

    /**
     * Stores one of the best canvas states during a run.
     */
    static final class CanvasSnapshot {
        static final int MAX_BEST_SNAPSHOTS = 5;

        final BufferedImage image;
        final double fitness;
        final int strokeIndex;

        CanvasSnapshot(BufferedImage image, double fitness, int strokeIndex) {
            this.image = image;
            this.fitness = fitness;
            this.strokeIndex = strokeIndex;
        }
    }

    // -------------------------------------------------------------------------
    // Genetic algorithm implementation
    // -------------------------------------------------------------------------

    /**
     * Simple genetic algorithm specialized for StrokeGene.
     *
     * It optimizes a single stroke on top of a fixed base canvas.
     */
    static final class GeneticAlgorithm {
        private final GAConfig config;
        private final BufferedImage target;
        private final BufferedImage baseCanvas;
        private final List<BufferedImage> strokes;
        private final Random random;

        private final int strokeCount;
        private final int imageWidth;
        private final int imageHeight;

        private final double minScale = 0.01;
        private final double maxScale = 1.0;
        private final double minAngle = 0.0;
        private final double maxAngle = 360.0;

        GeneticAlgorithm(GAConfig config,
                         BufferedImage target,
                         BufferedImage baseCanvas,
                         List<BufferedImage> strokes,
                         Random random) {
            this.config = Objects.requireNonNull(config);
            this.target = Objects.requireNonNull(target);
            this.baseCanvas = Objects.requireNonNull(baseCanvas);
            this.strokes = Objects.requireNonNull(strokes);
            this.random = Objects.requireNonNull(random);

            this.strokeCount = strokes.size();
            this.imageWidth = baseCanvas.getWidth();
            this.imageHeight = baseCanvas.getHeight();
        }

        /**
         * Runs the GA and returns the best found gene and its statistics.
         *
         * @param fitnessLogWriter optional writer for logging fitness per generation
         * @param strokeIndex      index of current stroke (for logging purposes)
         * @return StrokeGARunResult with best gene and fitness history
         */
        StrokeGARunResult run(PrintWriter fitnessLogWriter, int strokeIndex) {
            // Initialize population
            List<Individual> population = new ArrayList<>(config.populationSize);
            for (int i = 0; i < config.populationSize; i++) {
                StrokeGene gene = randomGene();
                population.add(new Individual(gene));
            }

            double[] bestHistory = new double[config.generations];
            double[] meanHistory = new double[config.generations];

            // Main GA loop
            for (int generation = 0; generation < config.generations; generation++) {
                evaluatePopulation(population);

                // Sort by fitness descending
                population.sort(Comparator.comparingDouble((Individual ind) -> ind.fitness).reversed());

                double bestFitness = population.get(0).fitness;
                double sum = 0.0;
                for (Individual ind : population) {
                    sum += ind.fitness;
                }
                double meanFitness = sum / population.size();

                bestHistory[generation] = bestFitness;
                meanHistory[generation] = meanFitness;

                if (fitnessLogWriter != null) {
                    fitnessLogWriter.printf(Locale.US,
                            "%d;%d;%.8f;%.8f%n",
                            strokeIndex,
                            generation + 1,
                            bestFitness,
                            meanFitness
                    );
                }

                if (generation == config.generations - 1) {
                    break;
                }

                // Reproduction: elitism + roulette selection + uniform crossover + mutation
                List<Individual> newPopulation = new ArrayList<>(config.populationSize);

                int elitismCount = Math.min(config.keepElitism, population.size());
                for (int i = 0; i < elitismCount; i++) {
                    newPopulation.add(population.get(i).deepCopy());
                }

                while (newPopulation.size() < config.populationSize) {
                    Individual parent1 = selectParent(population);
                    Individual parent2 = selectParent(population);
                    StrokeGene childGene = crossover(parent1.gene, parent2.gene);
                    mutate(childGene);
                    newPopulation.add(new Individual(childGene));
                }

                population = newPopulation;
            }

            // Final evaluation (population already evaluated and sorted in last generation)
            evaluatePopulation(population);
            population.sort(Comparator.comparingDouble((Individual ind) -> ind.fitness).reversed());
            Individual best = population.get(0);

            StrokeGARunResult result = new StrokeGARunResult();
            result.bestGene = best.gene.copy();
            result.bestFitness = best.fitness;
            result.bestFitnessHistory = bestHistory;
            result.meanFitnessHistory = meanHistory;

            // Compute final best image from best gene
            result.bestImage = imageFromGene(result.bestGene);

            return result;
        }

        private void evaluatePopulation(List<Individual> population) {
            for (Individual ind : population) {
                ind.fitness = evaluateGene(ind.gene);
            }
        }

        private double evaluateGene(StrokeGene gene) {
            BufferedImage candidate = imageFromGene(gene);
            double diff = ImageUtils.imageDifferenceL2(target, candidate);
            return 1.0 - diff;
        }

        /**
         * Generate image = baseCanvas + stroke described by gene.
         */
        private BufferedImage imageFromGene(StrokeGene gene) {
            BufferedImage strokeBase = strokes.get(
                    Math.max(0, Math.min(strokeCount - 1, gene.strokeIndex))
            );

            double scale = Math.max(minScale, Math.min(maxScale, gene.scale));
            double angle = gene.angle;

            BufferedImage scaled = ImageUtils.scaleStroke(strokeBase, scale);
            BufferedImage rotated = ImageUtils.rotateStroke(scaled, angle);

            int x = Math.max(0, Math.min(imageWidth - 1, gene.x));
            int y = Math.max(0, Math.min(imageHeight - 1, gene.y));

            Color strokeColor = ImageUtils.computeMeanColorUnderStroke(target, rotated, x, y);

            return ImageUtils.paintStroke(baseCanvas, rotated, strokeColor, x, y);
        }

        private StrokeGene randomGene() {
            int strokeIndex = random.nextInt(strokeCount);
            int x = random.nextInt(imageWidth);
            int y = random.nextInt(imageHeight);
            double scale = minScale + random.nextDouble() * (maxScale - minScale);
            double angle = minAngle + random.nextDouble() * (maxAngle - minAngle);
            return new StrokeGene(strokeIndex, x, y, scale, angle);
        }

        private StrokeGene crossover(StrokeGene a, StrokeGene b) {
            int strokeIndex = random.nextBoolean() ? a.strokeIndex : b.strokeIndex;
            int x = random.nextBoolean() ? a.x : b.x;
            int y = random.nextBoolean() ? a.y : b.y;
            double scale = random.nextBoolean() ? a.scale : b.scale;
            double angle = random.nextBoolean() ? a.angle : b.angle;
            return new StrokeGene(strokeIndex, x, y, scale, angle);
        }

        private void mutate(StrokeGene gene) {
            // Random replacement, similar to PyGAD's "random" mutation_by_replacement
            if (random.nextDouble() < config.mutationProbability) {
                gene.strokeIndex = random.nextInt(strokeCount);
            }
            if (random.nextDouble() < config.mutationProbability) {
                gene.x = random.nextInt(imageWidth);
            }
            if (random.nextDouble() < config.mutationProbability) {
                gene.y = random.nextInt(imageHeight);
            }
            if (random.nextDouble() < config.mutationProbability) {
                gene.scale = minScale + random.nextDouble() * (maxScale - minScale);
            }
            if (random.nextDouble() < config.mutationProbability) {
                gene.angle = minAngle + random.nextDouble() * (maxAngle - minAngle);
            }
        }

        /**
         * Roulette wheel selection (fitness-proportional).
         */
        private Individual selectParent(List<Individual> population) {
            double total = 0.0;
            for (Individual ind : population) {
                total += Math.max(0.0, ind.fitness);
            }

            if (total <= 0.0) {
                // All fitnesses are zero or negative, fallback to uniform random selection
                return population.get(random.nextInt(population.size()));
            }

            double r = random.nextDouble() * total;
            double acc = 0.0;

            for (Individual ind : population) {
                acc += Math.max(0.0, ind.fitness);
                if (acc >= r) {
                    return ind;
                }
            }

            return population.get(population.size() - 1);
        }

        /**
         * Simple individual wrapper.
         */
        static final class Individual {
            StrokeGene gene;
            double fitness;

            Individual(StrokeGene gene) {
                this.gene = gene;
                this.fitness = 0.0;
            }

            Individual deepCopy() {
                Individual copy = new Individual(this.gene.copy());
                copy.fitness = this.fitness;
                return copy;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Core painter
    // -------------------------------------------------------------------------

    /**
     * Core "artist" class that keeps target, current canvas and stroke library.
     */
    static final class GeneticPainterCore {
        private final BufferedImage target;
        private BufferedImage canvas;
        private final List<BufferedImage> strokes;
        private final GAConfig gaConfig;
        private final Random random;

        GeneticPainterCore(BufferedImage target,
                           BufferedImage initialCanvas,
                           List<BufferedImage> strokes,
                           GAConfig gaConfig,
                           Random random) {
            this.target = Objects.requireNonNull(target);
            this.canvas = Objects.requireNonNull(initialCanvas);
            this.strokes = Objects.requireNonNull(strokes);
            this.gaConfig = Objects.requireNonNull(gaConfig);
            this.random = Objects.requireNonNull(random);
        }

        /**
         * Runs GA to find one new stroke, updates the canvas and returns GA stats.
         */
        StrokeGARunResult drawStroke(PrintWriter fitnessLogWriter,
                                     int strokeIndex,
                                     boolean verbose) {
            BufferedImage baseCanvas = ImageUtils.copyImage(canvas);

            GeneticAlgorithm ga = new GeneticAlgorithm(
                    gaConfig,
                    target,
                    baseCanvas,
                    strokes,
                    random
            );

            StrokeGARunResult result = ga.run(fitnessLogWriter, strokeIndex);

            // Update canvas to the best image found by GA
            this.canvas = ImageUtils.copyImage(result.bestImage);

            // Compute overall canvas fitness after applying this stroke
            result.canvasFitnessAfterStroke = 1.0 - ImageUtils.imageDifferenceL2(target, this.canvas);

            if (verbose) {
                System.out.printf(Locale.US,
                        "Stroke %d: bestFitness = %.6f, canvasFitness = %.6f, gene = %s%n",
                        strokeIndex,
                        result.bestFitness,
                        result.canvasFitnessAfterStroke,
                        result.bestGene.toShortString()
                );
            }

            return result;
        }

        /**
         * Returns a deep copy of current canvas image.
         */
        BufferedImage getCanvasCopy() {
            return ImageUtils.copyImage(canvas);
        }
    }

    // -------------------------------------------------------------------------
    // Image utilities
    // -------------------------------------------------------------------------

    /**
     * Utility methods for image loading, copying, transforming and blending.
     */
    static final class ImageUtils {

        private ImageUtils() {
        }

        /**
         * Loads an image file and converts it to TYPE_INT_RGB.
         */
        static BufferedImage loadColorImage(File file) throws IOException {
            BufferedImage src = ImageIO.read(file);
            if (src == null) {
                throw new ImageLoadException("Failed to read image " + file);
            }

            if (src.getType() == BufferedImage.TYPE_INT_RGB) {
                return src;
            }

            BufferedImage dst = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = dst.createGraphics();
            g.drawImage(src, 0, 0, null);
            g.dispose();
            return dst;
        }

        /**
         * Creates a solid color canvas with the given dimensions.
         */
        static BufferedImage solidColorLike(int width, int height, Color color) {
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(color);
            g.fillRect(0, 0, width, height);
            g.dispose();
            return img;
        }

        /**
         * Deep copy of a BufferedImage.
         */
        static BufferedImage copyImage(BufferedImage src) {
            BufferedImage copy = new BufferedImage(
                    src.getWidth(),
                    src.getHeight(),
                    BufferedImage.TYPE_INT_RGB
            );
            Graphics2D g = copy.createGraphics();
            g.drawImage(src, 0, 0, null);
            g.dispose();
            return copy;
        }

        /**
         * Scales a grayscale stroke image by the given factor.
         */
        static BufferedImage scaleStroke(BufferedImage stroke, double scale) {
            int width = stroke.getWidth();
            int height = stroke.getHeight();
            int newWidth = Math.max(1, (int) Math.round(width * scale));
            int newHeight = Math.max(1, (int) Math.round(height * scale));

            BufferedImage scaled = new BufferedImage(newWidth, newHeight, BufferedImage.TYPE_BYTE_GRAY);
            Graphics2D g2 = scaled.createGraphics();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.drawImage(stroke, 0, 0, newWidth, newHeight, null);
            g2.dispose();
            return scaled;
        }

        /**
         * Rotates a grayscale stroke image around its center.
         */
        static BufferedImage rotateStroke(BufferedImage stroke, double angleDegrees) {
            int width = stroke.getWidth();
            int height = stroke.getHeight();

            double radians = Math.toRadians(angleDegrees);
            double sin = Math.abs(Math.sin(radians));
            double cos = Math.abs(Math.cos(radians));

            int newWidth = (int) Math.floor(width * cos + height * sin);
            int newHeight = (int) Math.floor(height * cos + width * sin);

            BufferedImage rotated = new BufferedImage(newWidth, newHeight, BufferedImage.TYPE_BYTE_GRAY);
            Graphics2D g2 = rotated.createGraphics();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

            AffineTransform at = new AffineTransform();
            at.translate(newWidth / 2.0, newHeight / 2.0);
            at.rotate(radians);
            at.translate(-width / 2.0, -height / 2.0);

            g2.drawRenderedImage(stroke, at);
            g2.dispose();

            return rotated;
        }

        /**
         * Computes mean RGB color of the target image under the given stroke mask.
         *
         * Mask is assumed to be grayscale; pixels with value 0 are ignored.
         */
        static Color computeMeanColorUnderStroke(BufferedImage target,
                                                 BufferedImage mask,
                                                 int centerX,
                                                 int centerY) {
            int maskWidth = mask.getWidth();
            int maskHeight = mask.getHeight();
            int imgWidth = target.getWidth();
            int imgHeight = target.getHeight();

            int xPos = centerX - maskWidth / 2;
            int yPos = centerY - maskHeight / 2;

            double sumR = 0.0;
            double sumG = 0.0;
            double sumB = 0.0;
            int count = 0;

            for (int my = 0; my < maskHeight; my++) {
                int ty = yPos + my;
                if (ty < 0 || ty >= imgHeight) {
                    continue;
                }
                for (int mx = 0; mx < maskWidth; mx++) {
                    int tx = xPos + mx;
                    if (tx < 0 || tx >= imgWidth) {
                        continue;
                    }

                    int maskVal = mask.getRaster().getSample(mx, my, 0);
                    if (maskVal == 0) {
                        continue;
                    }

                    int rgb = target.getRGB(tx, ty);
                    int r = (rgb >> 16) & 0xFF;
                    int g = (rgb >> 8) & 0xFF;
                    int b = rgb & 0xFF;

                    sumR += r;
                    sumG += g;
                    sumB += b;
                    count++;
                }
            }

            if (count == 0) {
                // Fallback to white if mask area is outside the image or fully transparent
                return Color.WHITE;
            }

            int meanR = (int) Math.round(sumR / count);
            int meanG = (int) Math.round(sumG / count);
            int meanB = (int) Math.round(sumB / count);

            meanR = clamp(meanR, 0, 255);
            meanG = clamp(meanG, 0, 255);
            meanB = clamp(meanB, 0, 255);

            return new Color(meanR, meanG, meanB);
        }

        /**
         * Paints a stroke onto a copy of the given canvas using alpha blending.
         *
         * For each pixel in the mask:
         *   alpha = maskPixel / 255.0
         *   outPixel = canvasPixel * (1 - alpha) + strokeColor * alpha
         */
        static BufferedImage paintStroke(BufferedImage canvas,
                                         BufferedImage mask,
                                         Color strokeColor,
                                         int centerX,
                                         int centerY) {
            BufferedImage output = copyImage(canvas);

            int maskWidth = mask.getWidth();
            int maskHeight = mask.getHeight();
            int imgWidth = canvas.getWidth();
            int imgHeight = canvas.getHeight();

            double sr = strokeColor.getRed();
            double sg = strokeColor.getGreen();
            double sb = strokeColor.getBlue();

            int xPos = centerX - maskWidth / 2;
            int yPos = centerY - maskHeight / 2;

            for (int my = 0; my < maskHeight; my++) {
                int ty = yPos + my;
                if (ty < 0 || ty >= imgHeight) {
                    continue;
                }
                for (int mx = 0; mx < maskWidth; mx++) {
                    int tx = xPos + mx;
                    if (tx < 0 || tx >= imgWidth) {
                        continue;
                    }

                    int maskVal = mask.getRaster().getSample(mx, my, 0);
                    if (maskVal == 0) {
                        continue;
                    }

                    double alpha = maskVal / 255.0;
                    int rgb = canvas.getRGB(tx, ty);
                    int br = (rgb >> 16) & 0xFF;
                    int bg = (rgb >> 8) & 0xFF;
                    int bb = rgb & 0xFF;

                    int nr = (int) Math.round(br * (1 - alpha) + sr * alpha);
                    int ng = (int) Math.round(bg * (1 - alpha) + sg * alpha);
                    int nb = (int) Math.round(bb * (1 - alpha) + sb * alpha);

                    nr = clamp(nr, 0, 255);
                    ng = clamp(ng, 0, 255);
                    nb = clamp(nb, 0, 255);

                    int newRgb = (nr << 16) | (ng << 8) | nb;
                    output.setRGB(tx, ty, newRgb);
                }
            }

            return output;
        }

        /**
         * Normalized L2 difference between two RGB images, similar to the Python version:
         *
         * diff = ||A - B||_2 / (width * height * channels * 255)
         *
         * where ||.||_2 is pixel-wise L2 norm over all channels and pixels.
         */
        static double imageDifferenceL2(BufferedImage a, BufferedImage b) {
            if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
                throw new IllegalArgumentException("Images must have the same size");
            }

            int width = a.getWidth();
            int height = a.getHeight();

            double sumSq = 0.0;

            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int rgbA = a.getRGB(x, y);
                    int rgbB = b.getRGB(x, y);

                    int ra = (rgbA >> 16) & 0xFF;
                    int ga = (rgbA >> 8) & 0xFF;
                    int ba = rgbA & 0xFF;

                    int rb = (rgbB >> 16) & 0xFF;
                    int gb = (rgbB >> 8) & 0xFF;
                    int bb = rgbB & 0xFF;

                    double dr = ra - rb;
                    double dg = ga - gb;
                    double db = ba - bb;

                    sumSq += dr * dr + dg * dg + db * db;
                }
            }

            double norm = Math.sqrt(sumSq);
            double denom = width * (double) height * 3.0 * 255.0;

            if (denom == 0.0) {
                return 0.0;
            }

            return norm / denom;
        }

        private static int clamp(int v, int min, int max) {
            if (v < min) return min;
            if (v > max) return max;
            return v;
        }
    }

    // -------------------------------------------------------------------------
    // Stroke library
    // -------------------------------------------------------------------------

    /**
     * Loads stroke masks (grayscale images) from a directory.
     */
    static final class StrokeLibrary {

        private StrokeLibrary() {
        }

        static List<BufferedImage> loadStrokes(File dir) throws IOException {
            if (!dir.isDirectory()) {
                throw new StrokeLoadException("Not a directory: " + dir);
            }

            File[] files = dir.listFiles(pathname -> {
                String name = pathname.getName().toLowerCase(Locale.ROOT);
                return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg");
            });

            if (files == null || files.length == 0) {
                throw new StrokeLoadException("No stroke images found in directory " + dir);
            }

            Arrays.sort(files);

            List<BufferedImage> strokes = new ArrayList<>();
            for (File f : files) {
                BufferedImage img = ImageIO.read(f);
                if (img == null) {
                    continue;
                }

                // Convert to grayscale TYPE_BYTE_GRAY
                BufferedImage gray = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
                Graphics2D g = gray.createGraphics();
                g.drawImage(img, 0, 0, null);
                g.dispose();

                strokes.add(gray);
            }

            if (strokes.isEmpty()) {
                throw new StrokeLoadException("No valid stroke images found in directory " + dir);
            }

            return strokes;
        }
    }

    // -------------------------------------------------------------------------
    // Exceptions
    // -------------------------------------------------------------------------

    /**
     * Base unchecked exception for this application.
     */
    static class GeneticPainterException extends RuntimeException {
        GeneticPainterException(String message) {
            super(message);
        }
    }

    /**
     * Exception for image loading errors.
     */
    static final class ImageLoadException extends GeneticPainterException {
        ImageLoadException(String message) {
            super(message);
        }
    }

    /**
     * Exception for configuration parsing/validation errors.
     */
    static final class ConfigException extends GeneticPainterException {
        ConfigException(String message) {
            super(message);
        }
    }

    /**
     * Exception for stroke loading problems.
     */
    static final class StrokeLoadException extends GeneticPainterException {
        StrokeLoadException(String message) {
            super(message);
        }
    }
}
