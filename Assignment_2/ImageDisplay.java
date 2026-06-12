import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.*;
import javax.swing.*;

/**
 * CS576 Assignment 2 – Content-Adaptive NxN Block DCT Image Encoder/Decoder
 *
 * Usage: java ImageDisplay InputImage M Q B
 *   M=1  fixed 8×8 DCT blocks
 *   M=2  variable NxN blocks (quadtree, N ∈ {2,4,8,16,32})
 *   Q    quantize DCT coefficients by 2^Q; -1 = auto-find from B
 *   B    target bits-per-pixel after gzip; -1.0 = use Q directly
 *
 * Press 'B' / 'b' to toggle block-boundary overlay.
 */
public class ImageDisplay {

    // -----------------------------------------------------------------------
    // Fields
    // -----------------------------------------------------------------------
    JFrame        frame;
    JLabel        lbIm1;
    BufferedImage imgOriginal;
    BufferedImage imgDecoded;

    int width  = 512;
    int height = 512;

    boolean showBoundaries = false;

    int    mode;
    int    quantizerQ;
    double bitsPerPixelB;
    String inputImagePath;

    /** Block list: each int[] = {bx, by, N} */
    List<int[]>    blockList;
    /** Quantized DCT coefficients: [blockIdx][channel 0-2][coeff 0..N*N-1] */
    List<int[][]>  quantizedData;

    /** Cosine look-up table cache keyed by block size N */
    final Map<Integer, double[][]> cosCache = new HashMap<>();

    
    // DCT / IDCT  (separable 1-D, ortho-normalised)

    /** Returns cosTable[u][x] = cos((2x+1)·u·π / 2N) for all u,x in [0,N). */
    private double[][] getCosTable(int N) {
        return cosCache.computeIfAbsent(N, n -> {
            double[][] t = new double[n][n];
            for (int u = 0; u < n; u++)
                for (int x = 0; x < n; x++)
                    t[u][x] = Math.cos((2 * x + 1) * u * Math.PI / (2.0 * n));
            return t;
        });
    }

    /** 1-D DCT-II (ortho).  F[u] = C(u)·√(2/N)·Σ_x f[x]·cos((2x+1)uπ/2N) */
    private double[] dct1D(double[] in, int N) {
        double   scale = Math.sqrt(2.0 / N);
        double[][] ct  = getCosTable(N);
        double[] out   = new double[N];
        for (int u = 0; u < N; u++) {
            double cu  = (u == 0) ? 1.0 / Math.sqrt(2.0) : 1.0;
            double sum = 0;
            for (int x = 0; x < N; x++) sum += in[x] * ct[u][x];
            out[u] = cu * scale * sum;
        }
        return out;
    }

    /** 1-D IDCT-III (ortho). f[x] = √(2/N)·Σ_u C(u)·F[u]·cos((2x+1)uπ/2N) */
    private double[] idct1D(double[] in, int N) {
        double   scale = Math.sqrt(2.0 / N);
        double[][] ct  = getCosTable(N);
        double[] out   = new double[N];
        for (int x = 0; x < N; x++) {
            double sum = 0;
            for (int u = 0; u < N; u++) {
                double cu = (u == 0) ? 1.0 / Math.sqrt(2.0) : 1.0;
                sum += cu * in[u] * ct[u][x];
            }
            out[x] = scale * sum;
        }
        return out;
    }

    /** Separable 2-D DCT: apply 1-D DCT to rows, then columns. */
    private double[][] dct2D(double[][] blk, int N) {
        double[][] tmp = new double[N][N];
        for (int y = 0; y < N; y++) tmp[y] = dct1D(blk[y], N);
        double[][] res = new double[N][N];
        for (int x = 0; x < N; x++) {
            double[] col = new double[N];
            for (int y = 0; y < N; y++) col[y] = tmp[y][x];
            double[] dc = dct1D(col, N);
            for (int y = 0; y < N; y++) res[y][x] = dc[y];
        }
        return res;
    }

    /** Separable 2-D IDCT: apply 1-D IDCT to columns, then rows. */
    private double[][] idct2D(double[][] blk, int N) {
        double[][] tmp = new double[N][N];
        for (int x = 0; x < N; x++) {
            double[] col = new double[N];
            for (int y = 0; y < N; y++) col[y] = blk[y][x];
            double[] ic = idct1D(col, N);
            for (int y = 0; y < N; y++) tmp[y][x] = ic[y];
        }
        double[][] res = new double[N][N];
        for (int y = 0; y < N; y++) res[y] = idct1D(tmp[y], N);
        return res;
    }

    // Block-decision helpers

    /** Luminance variance of the edge-clamped region (bx,by,size). */
    private double computeVariance(int bx, int by, int size) {
        double sum = 0, sumSq = 0;
        int cnt = size * size;
        for (int dy = 0; dy < size; dy++) {
            for (int dx = 0; dx < size; dx++) {
                int px  = Math.min(bx + dx, width  - 1);
                int py  = Math.min(by + dy, height - 1);
                int rgb = imgOriginal.getRGB(px, py);
                double lum = 0.299 * ((rgb >> 16) & 0xff)
                           + 0.587 * ((rgb >>  8) & 0xff)
                           + 0.114 * ( rgb        & 0xff);
                sum   += lum;
                sumSq += lum * lum;
            }
        }
        double mean = sum / cnt;
        return sumSq / cnt - mean * mean;
    }

    /**
     * Recursive quadtree block decision.
     * Block sizes: 32 → 16 → 8 → 4 → 2 (minimum = 2, per assignment spec).
     *
     * Threshold scales with block size so that the split decision is
     * approximately scale-invariant for natural images:
     *   threshold(N) = BASE_VAR_THRESHOLD * (N / 2)
     * with BASE_VAR_THRESHOLD = 40.
     *
     * Smooth regions → large blocks (less overhead, good compression).
     * High-texture / edge regions → small blocks (preserve local detail).
     */
    private static final double BASE_VAR_THRESHOLD = 40.0; //Change this to adjust M=2 behavior

    private void buildQuadtree(int bx, int by, int size, List<int[]> out) {
        if (bx >= width || by >= height) return;
        if (size <= 2) {
            out.add(new int[]{bx, by, 2});
            return;
        }
        double threshold = BASE_VAR_THRESHOLD * (size / 2.0);
        double var = computeVariance(bx, by, size);
        if (var < threshold) {
            out.add(new int[]{bx, by, size});
        } else {
            int half = size / 2;
            buildQuadtree(bx,        by,        half, out);
            buildQuadtree(bx + half, by,        half, out);
            buildQuadtree(bx,        by + half, half, out);
            buildQuadtree(bx + half, by + half, half, out);
        }
    }

    /** Build the full block list for the current mode. */
    private List<int[]> buildBlockList() {
        List<int[]> list = new ArrayList<>();
        if (mode == 1) {
            int N = 8;
            for (int by = 0; by < height; by += N)
                for (int bx = 0; bx < width; bx += N)
                    list.add(new int[]{bx, by, N});
        } else {
            int tile = 32;
            for (int by = 0; by < height; by += tile)
                for (int bx = 0; bx < width; bx += tile)
                    buildQuadtree(bx, by, tile, list);
        }
        return list;
    }

    // Core encode / decode pipeline

    /**
     * Extract one NxN pixel block for the given channel (0=R,1=G,2=B)
     * with level-shift (−128) and edge clamping.
     */
    private double[][] extractBlock(int bx, int by, int N, int ch) {
        double[][] blk = new double[N][N];
        for (int dy = 0; dy < N; dy++) {
            for (int dx = 0; dx < N; dx++) {
                int px  = Math.min(bx + dx, width  - 1);
                int py  = Math.min(by + dy, height - 1);
                int rgb = imgOriginal.getRGB(px, py);
                double v;
                switch (ch) {
                    case 0: v = (rgb >> 16) & 0xff; break;
                    case 1: v = (rgb >>  8) & 0xff; break;
                    default: v =  rgb        & 0xff; break;
                }
                blk[dy][dx] = v - 128.0;
            }
        }
        return blk;
    }

    /**
     * Full DCT → quantize → dequantize → IDCT pipeline for all blocks.
     * Fills imgDecoded, blockList, quantizedData.
     */
    private void processImage(int Q) {
        blockList     = buildBlockList();
        quantizedData = new ArrayList<>(blockList.size());

        double[][][] recon = new double[3][height][width];
        double qFactor = Math.pow(2.0, Q);

        for (int[] blk : blockList) {
            int bx = blk[0], by = blk[1], N = blk[2];
            int[][] bCoeffs = new int[3][N * N];

            for (int ch = 0; ch < 3; ch++) {
                double[][] pixels  = extractBlock(bx, by, N, ch);
                double[][] dctOut  = dct2D(pixels, N);

                // Quantize
                for (int i = 0; i < N; i++)
                    for (int j = 0; j < N; j++)
                        bCoeffs[ch][i * N + j] = (int) Math.round(dctOut[i][j] / qFactor);

                // Dequantize + IDCT
                double[][] dq = new double[N][N];
                for (int i = 0; i < N; i++)
                    for (int j = 0; j < N; j++)
                        dq[i][j] = bCoeffs[ch][i * N + j] * qFactor;

                double[][] rec = idct2D(dq, N);

                for (int dy = 0; dy < N; dy++)
                    for (int dx = 0; dx < N; dx++) {
                        int px = bx + dx, py = by + dy;
                        if (px < width && py < height)
                            recon[ch][py][px] = rec[dy][dx] + 128.0;
                    }
            }
            quantizedData.add(bCoeffs);
        }

        // Diagnostic: block-size distribution for M=2
        if (mode == 2) {
            Map<Integer, Integer> dist = new java.util.TreeMap<>();
            for (int[] blk : blockList)
                dist.merge(blk[2], 1, Integer::sum);
            System.out.print("Block distribution:");
            dist.forEach((n, cnt) -> System.out.printf("  %dx%d:%d", n, n, cnt));
            System.out.println();
        }

        // Assemble decoded image
        imgDecoded = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++)
            for (int x = 0; x < width; x++) {
                int r = clamp(recon[0][y][x]);
                int g = clamp(recon[1][y][x]);
                int b = clamp(recon[2][y][x]);
                imgDecoded.setRGB(x, y, 0xff000000 | (r << 16) | (g << 8) | b);
            }
    }

    private static int clamp(double v) {
        return (int) Math.max(0, Math.min(255, Math.round(v)));
    }

    // DCT file I/O

    /**
     * File format (binary, big-endian):
     *   int  width, height, mode, Q, numBlocks
     *   per block: byte N, then 3×N×N shorts (quantized DCT coefficients, R/G/B)
     * bx/by are omitted for both modes — positions are implicit in traversal order
     * (M=1: row-major 8×8 grid; M=2: quadtree NW→NE→SW→SE within each 32×32 tile).
     */
    private void saveDCTFile(String path) throws IOException {
        try (DataOutputStream dos = new DataOutputStream(
                new BufferedOutputStream(new FileOutputStream(path)))) {
            dos.writeInt(width);
            dos.writeInt(height);
            dos.writeInt(mode);
            dos.writeInt(quantizerQ);
            dos.writeInt(blockList.size());
            for (int i = 0; i < blockList.size(); i++) {
                int N         = blockList.get(i)[2];
                int[][] bCoef = quantizedData.get(i);
                dos.writeByte(N);
                for (int ch = 0; ch < 3; ch++)
                    for (int k = 0; k < N * N; k++)
                        dos.writeShort(bCoef[ch][k]);
            }
        }
    }

    // Q-search utilities (using gzip to estimate compressed bpp)

    /**
     * Compute the gzip-compressed size (bytes) of the DCT file that would be
     * produced for the given Q, without modifying any persistent state.
     */
    private long computeGzipSize(int Q) throws IOException {
        List<int[]> tmpBlocks = buildBlockList();
        double qFactor = Math.pow(2.0, Q);

        ByteArrayOutputStream baos = new ByteArrayOutputStream(1 << 20);
        try (GZIPOutputStream gzos = new GZIPOutputStream(baos);
             DataOutputStream  dos  = new DataOutputStream(gzos)) {

            dos.writeInt(width);
            dos.writeInt(height);
            dos.writeInt(mode);
            dos.writeInt(Q);
            dos.writeInt(tmpBlocks.size());

            for (int[] blk : tmpBlocks) {
                int bx = blk[0], by = blk[1], N = blk[2];
                dos.writeByte(N);
                for (int ch = 0; ch < 3; ch++) {
                    double[][] pixels = extractBlock(bx, by, N, ch);
                    double[][] dctOut = dct2D(pixels, N);
                    for (int i = 0; i < N; i++)
                        for (int j = 0; j < N; j++)
                            dos.writeShort((int) Math.round(dctOut[i][j] / qFactor));
                }
            }
        } // GZIPOutputStream closes and flushes here
        return baos.size();
    }

    /**
     * Binary search for the smallest Q in [0, MAX_Q] such that
     *   gzip(DCT_file) * 8 / (width × height) ≤ targetBpp.
     *
     * The search exploits the monotone property: higher Q → more zeros in
     * the quantized coefficients → smaller gzip output.  We binary-search
     * on Q and keep track of the best (smallest) Q that satisfies the
     * constraint.  O(log(MAX_Q)) gzip evaluations instead of O(MAX_Q).
     */
    private static final int MAX_Q = 20;

    private int findQForBpp(double targetBpp) throws IOException {
        long targetBytes = (long) Math.ceil(targetBpp * width * height / 8.0);
        System.out.println("Target bpp=" + targetBpp
                + "  target gzip bytes <= " + targetBytes);

        // MAX_Q may not be enough
        long gzMax = computeGzipSize(MAX_Q);
        System.out.printf("  Q=%2d  gzip=%7d bytes  bpp=%.4f%n",
                MAX_Q, gzMax, gzMax * 8.0 / (width * height));
        if (gzMax > targetBytes) {
            System.out.println("  Target unreachable; using Q=" + MAX_Q);
            return MAX_Q;
        }

        // Q=0 may already satisfy
        long gzMin = computeGzipSize(0);
        System.out.printf("  Q=%2d  gzip=%7d bytes  bpp=%.4f%n",
                0, gzMin, gzMin * 8.0 / (width * height));
        if (gzMin <= targetBytes) return 0;

        // Binary search: invariant lo never satisfies (gz > target), hi always satisfies (gz <= target)
        int lo = 0, hi = MAX_Q;
        while (hi - lo > 1) {
            int mid = (lo + hi) / 2;
            long gz = computeGzipSize(mid);
            System.out.printf("  Q=%2d  gzip=%7d bytes  bpp=%.4f%n",
                    mid, gz, gz * 8.0 / (width * height));
            if (gz <= targetBytes) hi = mid;
            else                   lo = mid;
        }
        // hi satisfies constraint (gzip <= target); lo does not — must pick hi per spec
        System.out.println("Chosen Q=" + hi);
        return hi;
    }

    // Image reading  (from starter code)

    private void readImageRGB(int w, int h, String imgPath, BufferedImage img) {
        try {
            int frameLength = w * h * 3;
            File file = new File(imgPath);
            RandomAccessFile raf = new RandomAccessFile(file, "r");
            raf.seek(0);
            byte[] bytes = new byte[frameLength];
            raf.read(bytes);
            raf.close();

            int ind = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    byte r = bytes[ind];
                    byte g = bytes[ind + h * w];
                    byte b = bytes[ind + h * w * 2];
                    int pix = 0xff000000
                            | ((r & 0xff) << 16)
                            | ((g & 0xff) <<  8)
                            | ( b & 0xff);
                    img.setRGB(x, y, pix);
                    ind++;
                }
            }
        } catch (FileNotFoundException e) { e.printStackTrace(); }
          catch (IOException           e) { e.printStackTrace(); }
    }

    // Display

    /** Build the display image: decoded pixels + optional boundary overlay. */
    private BufferedImage buildDisplayImage() {
        BufferedImage disp = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = disp.createGraphics();
        g2.drawImage(imgDecoded, 0, 0, null);

        if (showBoundaries && blockList != null) {
            g2.setColor(Color.RED);
            g2.setStroke(new BasicStroke(0.3f));
            for (int[] blk : blockList) {
                int bx = blk[0], by = blk[1], N = blk[2];
                g2.drawRect(bx, by, N - 1, N - 1);
            }
        }
        g2.dispose();
        return disp;
    }

    private void refreshDisplay() {
        lbIm1.setIcon(new ImageIcon(buildDisplayImage()));
        frame.repaint();
    }

    // Entry point

    public void run(String[] args) {
        if (args.length < 4) {
            System.err.println("Usage: java ImageDisplay InputImage M Q B");
            System.exit(1);
        }

        inputImagePath = args[0];
        mode           = Integer.parseInt(args[1]);
        quantizerQ     = Integer.parseInt(args[2]);
        bitsPerPixelB  = Double.parseDouble(args[3]);

        // Validate
        if (quantizerQ != -1 && bitsPerPixelB > 0) {
            System.err.println("ERROR: Q and B cannot both be specified.");
            System.exit(1);
        }

        // Read source image
        imgOriginal = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        readImageRGB(width, height, inputImagePath, imgOriginal);

        try {
            // Determine Q
            if (quantizerQ == -1) {
                System.out.println("Searching for Q to achieve bpp=" + bitsPerPixelB + " ...");
                quantizerQ = findQForBpp(bitsPerPixelB);
            }

            // Full encode / decode
            System.out.println("Processing with Q=" + quantizerQ + " mode=" + mode + " ...");
            processImage(quantizerQ);

            // Save .DCT file
            String dctPath = dctOutputPath(inputImagePath);
            saveDCTFile(dctPath);
            long dctBytes = new File(dctPath).length();
            double bpp = dctBytes * 8.0 / (width * height);
            System.out.printf("Saved %s  (%d bytes, %.4f raw bpp)%n", dctPath, dctBytes, bpp);

        } catch (IOException e) {
            e.printStackTrace();
        }

        // Build window
        frame = new JFrame("CS576 DCT [M=" + mode + " Q=" + quantizerQ + "]  – "
                + new File(inputImagePath).getName());
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        GridBagLayout      gbl = new GridBagLayout();
        GridBagConstraints gbc = new GridBagConstraints();
        frame.getContentPane().setLayout(gbl);

        lbIm1 = new JLabel(new ImageIcon(buildDisplayImage()));
        gbc.fill    = GridBagConstraints.HORIZONTAL;
        gbc.anchor  = GridBagConstraints.CENTER;
        gbc.weightx = 0.5;
        gbc.gridx   = 0;
        gbc.gridy   = 0;
        frame.getContentPane().add(lbIm1, gbc);

        // Keyboard listener for block-boundary toggle
        frame.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                char c = e.getKeyChar();
                if (c == 'b' || c == 'B') {
                    showBoundaries = !showBoundaries;
                    System.out.println("Block boundaries: " + (showBoundaries ? "ON" : "OFF"));
                    refreshDisplay();
                }
            }
        });
        frame.setFocusable(true);
        frame.pack();
        frame.setVisible(true);
    }

    /** Derives the .DCT output path from the input path. */
    private static String dctOutputPath(String imgPath) {
        int dot = imgPath.lastIndexOf('.');
        String base = (dot >= 0) ? imgPath.substring(0, dot) : imgPath;
        return base + ".DCT";
    }

    public static void main(String[] args) {
        ImageDisplay inst = new ImageDisplay();
        inst.run(args);
    }
}
