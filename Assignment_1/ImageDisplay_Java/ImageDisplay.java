
import java.awt.*;
import java.awt.image.*;
import java.io.*;
import javax.swing.*;


public class ImageDisplay {

	JFrame frame;
	JLabel lbIm1;
	BufferedImage imgOne;

	// Modify the height and width values here to read and display an image with
  	// different dimensions. 
	int width = 512;
	int height = 512;

	// Parse command line args into a configuration object.
	private ProgramArgs parseArgs(String[] args) {
		if (args == null || args.length < 1) {
			System.out.println("Usage: java ImageDisplay <imagePath> [<scale> <Q> <M>]");
			System.exit(1);
		}
		ProgramArgs cfg = new ProgramArgs();
		cfg.imagePath = args[0];
		if (args.length >= 4) {
			cfg.scale = Double.parseDouble(args[1]);
			cfg.qBits = Integer.parseInt(args[2]);
			cfg.mode = Integer.parseInt(args[3]);
			cfg.hasFullArgs = true;
		} else {
			cfg.hasFullArgs = false;
		}
		return cfg;
	}

	// Validate arguments.
	private void validateArgs(ProgramArgs cfg) {
		if (!cfg.hasFullArgs) {
			return;
		}
		if (cfg.scale <= 0.0 || cfg.scale > 1.0) {
			System.out.println("Scale must be > 0 and <= 1");
			System.exit(1);
		}
		if (cfg.qBits < 1 || cfg.qBits > 24 || (cfg.qBits % 3 != 0)) {
			System.out.println("Q must be between 1 and 24 and a multiple of 3");
			System.exit(1);
		}
		if (cfg.mode != -1 && cfg.mode != 256 && (cfg.mode < 0 || cfg.mode > 255)) {
			System.out.println("Mode must be -1, 256, or between 0 and 255");
			System.exit(1);
		}
	}

	// Resample with 3x3 averaging filter. Border uses only valid neighbors.
	private BufferedImage resampleWithFilter(BufferedImage src, double scale) {
		// Get the width and height of the source image
		int srcW = src.getWidth();
		int srcH = src.getHeight();
		// Calculate the width and height of the output image
		int outW = (int) Math.round(srcW * scale);
		int outH = (int) Math.round(srcH * scale);
		// Create a new BufferedImage with the output width and height
		BufferedImage out = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);

		for (int y = 0; y < outH; y++) {
			for (int x = 0; x < outW; x++) {
				double srcX = x / scale;
				double srcY = y / scale;
				int cx = (int) Math.round(srcX);
				int cy = (int) Math.round(srcY);
				cx = Math.max(0, Math.min(srcW - 1, cx));
				cy = Math.max(0, Math.min(srcH - 1, cy));

				int sumR = 0;
				int sumG = 0;
				int sumB = 0;
				int count = 0;

				for (int dy = -1; dy <= 1; dy++) {
					for (int dx = -1; dx <= 1; dx++) {
						int sx = cx + dx;
						int sy = cy + dy;
						if (sx < 0 || sx >= srcW || sy < 0 || sy >= srcH) {
							continue;
						}
						int rgb = src.getRGB(sx, sy);
						int r = (rgb >> 16) & 0xff;
						int g = (rgb >> 8) & 0xff;
						int b = rgb & 0xff;
						sumR += r;
						sumG += g;
						sumB += b;
						count++;
					}
				}

				int r = (int) Math.round(sumR / (double) count);
				int g = (int) Math.round(sumG / (double) count);
				int b = (int) Math.round(sumB / (double) count);
				int pix = 0xff000000 | (r << 16) | (g << 8) | b;
				out.setRGB(x, y, pix);
			}
		}

		return out;
	}

	// Quantize image based on Q and M.
	private BufferedImage quantizeImage(BufferedImage src, int qBits, int mode) {
		int bitsPerChannel = qBits / 3;
		if (bitsPerChannel >= 8) {
			return src;
		}

		int[] lutR = null;
		int[] lutG = null;
		int[] lutB = null;

		if (mode == -1) {
			lutR = buildUniformLUT(bitsPerChannel);
			lutG = lutR;
			lutB = lutR;
		} else if (mode == 256) {
			int[] histR = new int[256];
			int[] histG = new int[256];
			int[] histB = new int[256];
			for (int y = 0; y < src.getHeight(); y++) {
				for (int x = 0; x < src.getWidth(); x++) {
					int rgb = src.getRGB(x, y);
					histR[(rgb >> 16) & 0xff]++;
					histG[(rgb >> 8) & 0xff]++;
					histB[rgb & 0xff]++;
				}
			}
			lutR = buildOptimalLUT(histR, bitsPerChannel);
			lutG = buildOptimalLUT(histG, bitsPerChannel);
			lutB = buildOptimalLUT(histB, bitsPerChannel);
		} else {
			lutR = buildLogLUT(bitsPerChannel, mode);
			lutG = lutR;
			lutB = lutR;
		}

		BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < src.getHeight(); y++) {
			for (int x = 0; x < src.getWidth(); x++) {
				int rgb = src.getRGB(x, y);
				int r = (rgb >> 16) & 0xff;
				int g = (rgb >> 8) & 0xff;
				int b = rgb & 0xff;
				int qr = lutR[r];
				int qg = lutG[g];
				int qb = lutB[b];
				int pix = 0xff000000 | (qr << 16) | (qg << 8) | qb;
				out.setRGB(x, y, pix);
			}
		}
		return out;
	}

	private int[] buildUniformLUT(int bitsPerChannel) {
		int levels = 1 << bitsPerChannel;
		int[] lut = new int[256];
		double step = 256.0 / levels;
		for (int v = 0; v < 256; v++) {
			int bin = (int) Math.floor(v / step);
			if (bin >= levels) {
				bin = levels - 1;
			}
			int center = (int) Math.round(bin * step + step / 2.0);
			if (center < 0) {
				center = 0;
			} else if (center > 255) {
				center = 255;
			}
			lut[v] = center;
		}
		return lut;
	}

	private int[] buildLogLUT(int bitsPerChannel, int pivot) {
		int levels = 1 << bitsPerChannel;
		if (levels >= 256) {
			int[] identity = new int[256];
			for (int i = 0; i < 256; i++) {
				identity[i] = i;
			}
			return identity;
		}
		pivot = Math.max(0, Math.min(255, pivot));
		int[] boundaries = buildPivotWeightedBoundaries(levels, pivot);

		int[] lut = new int[256];
		int idx = 0;
		for (int v = 0; v < 256; v++) {
			while (idx < levels - 1 && v > boundaries[idx + 1]) {
				idx++;
			}
			int center = (boundaries[idx] + boundaries[idx + 1]) / 2;
			lut[v] = center;
		}
		return lut;
	}

	/**
	 * Build non-uniform boundaries with density continuously controlled by pivot.
	 * Higher sampling density is assigned near pivot (smaller intervals near pivot).
	 */
	private int[] buildPivotWeightedBoundaries(int levels, int pivot) {
		int[] boundaries = new int[levels + 1];
		boundaries[0] = 0;
		boundaries[levels] = 255;
		if (levels <= 1) {
			return boundaries;
		}

		double alpha = 1.0;
		double[] prefix = new double[257];
		prefix[0] = 0.0;
		for (int v = 0; v < 256; v++) {
			double distance = Math.abs(v - pivot);
			double weight = 1.0 / Math.pow(distance + 1.0, alpha);
			prefix[v + 1] = prefix[v] + weight;
		}

		double total = prefix[256];
		int pos = 0;
		int prev = 0;
		for (int i = 1; i < levels; i++) {
			double target = total * i / levels;
			while (pos < 255 && prefix[pos + 1] < target) {
				pos++;
			}
			if (pos < prev) {
				pos = prev;
			}
			boundaries[i] = pos;
			prev = pos;
		}
		return boundaries;
	}

	// Optimal interval quantization using dp.
	private int[] buildOptimalLUT(int[] histogram, int bitsPerChannel) {
		int levels = 1 << bitsPerChannel;
		int[] lut = new int[256];
		if (levels >= 256) {
			for (int i = 0; i < 256; i++) {
				lut[i] = i;
			}
			return lut;
		}

		int n = 256;
		double[] prefixCount = new double[n + 1];
		double[] prefixSum = new double[n + 1];
		double[] prefixSumSq = new double[n + 1];
		for (int i = 0; i < n; i++) {
			double c = histogram[i];
			prefixCount[i + 1] = prefixCount[i] + c;
			prefixSum[i + 1] = prefixSum[i] + c * i;
			prefixSumSq[i + 1] = prefixSumSq[i] + c * i * i;
		}

		double[][] dp = new double[levels][n];
		int[][] prev = new int[levels][n];

		for (int j = 0; j < n; j++) {
			dp[0][j] = intervalError(0, j, prefixCount, prefixSum, prefixSumSq);
			prev[0][j] = 0;
		}

		for (int k = 1; k < levels; k++) {
			for (int j = 0; j < n; j++) {
				dp[k][j] = Double.POSITIVE_INFINITY;
				prev[k][j] = 0;
			}
			for (int j = k; j < n; j++) {
				double best = Double.POSITIVE_INFINITY;
				int bestI = k;
				for (int i = k; i <= j; i++) {
					double cost = dp[k - 1][i - 1] + intervalError(i, j, prefixCount, prefixSum, prefixSumSq);
					if (cost < best) {
						best = cost;
						bestI = i;
					}
				}
				dp[k][j] = best;
				prev[k][j] = bestI;
			}
		}

		int[] boundaries = new int[levels + 1];
		boundaries[levels] = n - 1;
		int j = n - 1;
		for (int k = levels - 1; k >= 1; k--) {
			int i = prev[k][j];
			boundaries[k] = i;
			j = i - 1;
		}
		boundaries[0] = 0;

		for (int k = 0; k < levels; k++) {
			int start = boundaries[k];
			int end = (k == levels - 1) ? n - 1 : boundaries[k + 1] - 1;
			if (end < start) {
				end = start;
			}
			double count = rangeCount(start, end, prefixCount);
			double sum = rangeSum(start, end, prefixSum);
			int rep;
			if (count <= 0) {
				rep = (start + end) / 2;
			} else {
				rep = (int) Math.round(sum / count);
			}
			if (rep < 0) {
				rep = 0;
			} else if (rep > 255) {
				rep = 255;
			}
			for (int v = start; v <= end; v++) {
				lut[v] = rep;
			}
		}

		return lut;
	}

	private double intervalError(int i, int j, double[] prefixCount, double[] prefixSum, double[] prefixSumSq) {
		double count = rangeCount(i, j, prefixCount);
		if (count <= 0) {
			return 0.0;
		}
		double sum = rangeSum(i, j, prefixSum);
		double sumSq = rangeSum(i, j, prefixSumSq);
		double mean = sum / count;
		return sumSq - 2.0 * mean * sum + mean * mean * count;
	}

	private double rangeCount(int i, int j, double[] prefixCount) {
		return prefixCount[j + 1] - prefixCount[i];
	}

	private double rangeSum(int i, int j, double[] prefixSum) {
		return prefixSum[j + 1] - prefixSum[i];
	}

	// MSE
	private double computeMSE(BufferedImage original, BufferedImage output) {
		int w = original.getWidth();
		int h = original.getHeight();
		double sumSq = 0.0;
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int o = original.getRGB(x, y);
				int p = output.getRGB(x, y);
				int dr = ((o >> 16) & 0xff) - ((p >> 16) & 0xff);
				int dg = ((o >> 8) & 0xff) - ((p >> 8) & 0xff);
				int db = (o & 0xff) - (p & 0xff);
				sumSq += dr * dr + dg * dg + db * db;
			}
		}
		return sumSq;
	}

	// MAE.
	private double computeMAE(BufferedImage original, BufferedImage output) {
		int w = original.getWidth();
		int h = original.getHeight();
		double sum = 0.0;
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int o = original.getRGB(x, y);
				int p = output.getRGB(x, y);
				int dr = Math.abs(((o >> 16) & 0xff) - ((p >> 16) & 0xff));
				int dg = Math.abs(((o >> 8) & 0xff) - ((p >> 8) & 0xff));
				int db = Math.abs((o & 0xff) - (p & 0xff));
				sum += dr + dg + db;
			}
		}
		return sum;
	}

	private static class ProgramArgs {
		public int mode;
		public int qBits;
		public double scale;
		public String imagePath;
		public boolean hasFullArgs;
	}

	/** Read Image RGB
	 *  Reads the image of given width and height at the given imgPath into the provided BufferedImage.
	 */
	private void readImageRGB(int width, int height, String imgPath, BufferedImage img)
	{
		try
		{
			int frameLength = width* height* 3;

			File file = new File(imgPath);
			RandomAccessFile raf = new RandomAccessFile(file, "r");
			raf.seek(0);

			long len = frameLength;
			byte[] bytes = new byte[(int) len];

			raf.read(bytes);

			int ind = 0;
			for(int y = 0; y < height; y++)
			{
				for(int x = 0; x < width; x++)
				{
					byte a = 0;
					byte r = bytes[ind];
					byte g = bytes[ind + height * width];
					byte b = bytes[ind + height * width* 2];

					int pix = 0xff000000 | ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff);
					//int pix = ((a << 24) + (r << 16) + (g << 8) + b);
					img.setRGB(x ,y ,pix);
					ind ++;
				}
			}
		}
		catch (FileNotFoundException e) 
		{
			e.printStackTrace();
		} 
		catch (IOException e) 
		{
			e.printStackTrace();
		}
	}

	public void showIms(String[] args){
		ProgramArgs cfg = parseArgs(args);
		if (!cfg.hasFullArgs) {
			imgOne = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
			readImageRGB(width, height, cfg.imagePath, imgOne);
		} else {
			validateArgs(cfg);
			BufferedImage original = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
			readImageRGB(width, height, cfg.imagePath, original);

			BufferedImage processed = original;
			if (Math.abs(cfg.scale - 1.0) > 1e-6) {
				processed = resampleWithFilter(processed, cfg.scale);
			}
			processed = quantizeImage(processed, cfg.qBits, cfg.mode);
			imgOne = processed;

			// Analysis: print MSE,MAE (same format as analysis_mse_mae_long.csv). Comment out because it's not needed.
			// if (Math.abs(cfg.scale - 1.0) <= 1e-6) {
			// 	String name = new File(cfg.imagePath).getName();
			// 	if (name.toLowerCase().endsWith(".rgb")) {
			// 		name = name.substring(0, name.length() - 4);
			// 	}
			// 	double mse = computeMSE(original, processed);
			// 	double mae = computeMAE(original, processed);
			// 	System.out.println(name + "," + cfg.mode + "," + cfg.qBits + "," + mse + "," + mae);
			// }
		}

		// Use label to display the image
		frame = new JFrame();
		GridBagLayout gLayout = new GridBagLayout();
		frame.getContentPane().setLayout(gLayout);

		lbIm1 = new JLabel(new ImageIcon(imgOne));

		GridBagConstraints c = new GridBagConstraints();
		c.fill = GridBagConstraints.HORIZONTAL;
		c.anchor = GridBagConstraints.CENTER;
		c.weightx = 0.5;
		c.gridx = 0;
		c.gridy = 0;

		c.fill = GridBagConstraints.HORIZONTAL;
		c.gridx = 0;
		c.gridy = 1;
		frame.getContentPane().add(lbIm1, c);

		frame.pack();
		frame.setVisible(true);
	}

	/** Format double for CSV without scientific notation (match Python output). */
	private static String formatCsvDouble(double x) {
		if (x == (long) x) {
			return Long.toString((long) x) + ".0";
		}
		return String.format("%.6f", x).replaceFirst("\\.?0+$", "");
	}

	/** Analysis mode: scan images in dir, run all Q/M combinations, write CSV. No GUI. */
	private void runAnalysis(String[] args) {
		String imageDir = args.length >= 2 ? args[1] : "../sample_images";
		String outCsv = args.length >= 3 ? args[2] : "analysis_java_output.csv";
		File dir = new File(imageDir);
		if (!dir.isDirectory()) {
			System.err.println("Not a directory: " + imageDir);
			System.exit(1);
		}
		String[] list = dir.list((d, name) -> name.toLowerCase().endsWith(".rgb"));
		if (list == null || list.length == 0) {
			System.err.println("No .rgb files in " + imageDir);
			System.exit(1);
		}
		java.util.Arrays.sort(list);
		int[] qValues = { 3, 6, 9, 12, 15, 18, 21, 24 };
		int[] mValues = { -1, 128, 256 };
		StringBuilder sb = new StringBuilder();
		sb.append("Image,M,Q,MSE,MAE\n");
		for (String fileName : list) {
			String path = new File(dir, fileName).getPath();
			String name = fileName.toLowerCase().endsWith(".rgb")
				? fileName.substring(0, fileName.length() - 4) : fileName;
			BufferedImage original = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
			readImageRGB(width, height, path, original);

			for (int m : mValues) {
				for (int q : qValues) {
					BufferedImage processed = quantizeImage(original, q, m);
					double mseVal = computeMSE(original, processed);
					double maeVal = computeMAE(original, processed);
					sb.append(name).append(",").append(m).append(",").append(q).append(",")
						.append(formatCsvDouble(mseVal)).append(",").append(formatCsvDouble(maeVal)).append("\n");
				}
			}
		}
		try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(new FileOutputStream(outCsv), "UTF-8"))) {
			pw.print(sb.toString());
		} catch (IOException e) {
			System.err.println("Failed to write " + outCsv + ": " + e.getMessage());
			System.exit(1);
		}
		System.out.println("Written " + outCsv);
	}

	public static void main(String[] args) {
		// Analysis mode: uncomment to run batch MSE/MAE and output CSV.
		// if (args != null && args.length >= 1 && ("--analysis".equals(args[0]) || "-a".equals(args[0]))) {
		// 	ImageDisplay ren = new ImageDisplay();
		// 	ren.runAnalysis(args);
		// 	return;
		// }
		ImageDisplay ren = new ImageDisplay();
		ren.showIms(args);
	}

}
