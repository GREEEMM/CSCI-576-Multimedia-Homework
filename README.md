# CSCI 576 — Multimedia Systems

Assignments for CSCI 576 (Multimedia Systems Design), Spring 2026.

---

## Assignment 1 — Raw RGB Image Display

Reads and displays raw uncompressed RGB image files (`.rgb` format) using Java Swing.

The `.rgb` format stores pixel data as a flat byte stream arranged plane-by-plane:
all R values first, then all G values, then all B values (not interleaved).
The program reconstructs a `BufferedImage` from this layout and renders it in a window.

**Usage:**
```
cd Assignment_1/ImageDisplay_Java
javac ImageDisplay.java
java ImageDisplay <image.rgb> <width> <height>
```

---

## Assignment 2 — DCT-Based Image Compression

Implements block-DCT image compression in two modes, with a tunable quantization step Q.

**Mode M=1 — Fixed 8×8 blocks:**
Divides the image into a uniform grid of 8×8 blocks. Applies 2D DCT to each block,
quantizes the coefficients by Q, and reconstructs the image via inverse DCT.

**Mode M=2 — Adaptive quad-tree blocks:**
Recursively subdivides 32×32 tiles (NW→NE→SW→SE) into smaller blocks (down to 2×2)
based on image texture/variance. Smooth regions use large blocks; edges and textures
use small blocks. This mimics the adaptive encoding strategy in JPEG 2000 / modern codecs.

Compressed coefficients are written to a `.DCT` binary file alongside the input image,
which can then be gzip'd to evaluate effective compression ratio.

**Usage:**
```
cd Assignment_2
javac ImageDisplay.java
java ImageDisplay <image.rgb> <M> <Q> <B>
# M: mode (1 or 2), Q: quantization step, B: toggle original/reconstructed view
```

DCT is applied independently to R, G, B channels (no YCbCr conversion).
