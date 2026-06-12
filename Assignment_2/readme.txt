1. Use command java ImageDisplay <InputImage> <M> <Q> <B>

2. Use B/b to toggle.

3.   <InputImage>.DCT
      Binary file of quantized DCT coefficients written alongside the
      input image.  Use this file for gzip/zip compression evaluation.

      File format (big-endian binary):
        int   width
        int   height
        int   mode  (1 or 2)
        int   Q     (the actual Q value used)
        int   numBlocks

      Both modes (M=1 and M=2) — block positions (bx/by) are NOT stored.
      per block:
        byte   N            (block size; 8 for M=1, one of {2,4,8,16,32} for M=2)
        short  [N*N]        (quantized DCT coefficients, channel R)
        short  [N*N]        (quantized DCT coefficients, channel G)
        short  [N*N]        (quantized DCT coefficients, channel B)

      Block positions are implicit in the deterministic traversal order:
        M=1: row-major 8×8 grid, left-to-right, top-to-bottom
        M=2: image divided into 32×32 tiles (left-to-right, top-to-bottom),
             each tile recursively subdivided NW → NE → SW → SE;
             only leaf nodes are written to the bitstream
      Encoder and decoder must use identical traversal logic to reconstruct
      positions. Omitting bx/by saves 4 bytes per block (critical for M=2
      high-texture images that split into many small blocks).

4. Known Limitations
  
  • This algorithm is deterministic:
    Smooth or uniform regions → large blocks (32×32 or 16×16)
    Textured or edge-heavy regions → small blocks (2×2, 4×4 or 8×8)

  • Image dimensions are assumed to be 512×512.  The code handles
    non-multiple-of-8 (or non-multiple-of-32) images via edge clamping,
    but the width/height fields at the top of ImageDisplay.java may need
    updating for other sizes.

  • All processing is done in the RGB colour space.  No YCbCr conversion
    is performed; DCT is applied independently to R, G, and B.

  • The .DCT file stores raw quantized coefficients (not entropy-coded).
    Compression quality is evaluated by gzip'ing this file externally.

  • Q max set to 20. This should be enough (but can be changed in the code).

  • Block positions are implicit for both modes and depend on the
    deterministic traversal order. Encoder and decoder must
    use identical traversal logic.