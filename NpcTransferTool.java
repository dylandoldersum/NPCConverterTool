package misc;

import store.io.InputStream;
import store.io.OutputStream;
import store.FileStore;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * OSRS (Revision 201) → Matrix 718/727 NPC Transfer Tool
 *
 * Transfers NpcDefinition and all associated data:
 *   - Models          (OSRS Index 7  → Matrix Index 7,  offset +200_000)
 *   - FrameMaps       (OSRS Index 0  → Matrix Index 0,  offset +20_000)
 *   - Frames          (OSRS Index 1  → Matrix Index 1,  offset +20_000)
 *   - Sequences       (OSRS Index 20 → Matrix Index 20, offset +20_000)
 *   - RenderAnims     (OSRS Index 2/Arc 32 → Matrix Index 2/Arc 32, offset +0)
 *   - NpcDefinition   (OSRS Index 18 → Matrix Index 18, next free ID)
 *
 * FIXES:
 *   - Opcode 13: idleAnimation = 2 bytes (was incorrectly 10 bytes — root cause of broken anims!)
 *   - Opcode 14: walkAnimation = 2 bytes (added)
 *   - Opcode 15: anInt2165     = 2 bytes (added)
 *   - Opcode 16: anInt2189     = 2 bytes (added)
 *   - Opcode 17: walk+rotate anims = 8 bytes (added)
 *   - Opcode 41: retexture array (added, variable length)
 *   - Opcode 60: chatHeads array (added, variable length)
 *   - Opcode 102: headIcon = 2 bytes (added, was missing)
 *   - Opcode 107: clickable flag = 0 bytes (was incorrectly 2 bytes!)
 *   - Rev201 NPCs have no renderEmote (opcode 127) — idle/walk transferred directly as sequences
 *   - Client crash fix: idleAnim/walkAnim remapped and re-encoded via opcodes 13/14
 *
 * @author Generated for Matrix 718/727
 */
public class NpcTransferTool extends JFrame {

    // -------------------------------------------------------------------------
    // Offsets
    // -------------------------------------------------------------------------
    private static final int MODEL_OFFSET       = 200_000;
    private static final int SEQS_OFFSET        = 20_000;
    private static final int BASE_OFFSET        = 8_000;    // FrameMaps  (OSRS Index 1 → Matrix Index 1)
    private static final int FRAMES_OFFSET      = 8_000;    // Frames     (OSRS Index 0 → Matrix Index 0)
    private static final int RENDER_ANIM_OFFSET = 0;        // RenderAnims stay at same ID

    // -------------------------------------------------------------------------
    // Cache archive/index helpers
    // -------------------------------------------------------------------------
    private static final int BITS_NPC      = 7;   // id >>> 7, id & 0x7f
    private static final int BITS_SEQ      = 7;   // id >>> 7, id & 0x7f
    private static final int RENDER_ARCHIVE = 32;

    // -------------------------------------------------------------------------
    // UI components
    // -------------------------------------------------------------------------
    private JTextField osrsCachePath;
    private JTextField matrixCachePath;
    private JTextField npcIdField;
    private JTextArea  logArea;
    private JButton    transferButton;
    private JCheckBox  transferAllAssociated;

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------
    private final Map<Integer, Integer> packedModels      = new HashMap<>();
    private final Map<Integer, Integer> packedSeqs        = new HashMap<>();
    private final Map<Integer, Integer> packedFrameMaps   = new HashMap<>();
    private final Map<Integer, Integer> packedFrames      = new HashMap<>();
    /** Buffer: matrixArchiveId → (fileId → bytes), flushed together after all seqs processed */
    private final Map<Integer, Map<Integer, byte[]>> pendingFrameArchives = new HashMap<>();
    private final Map<Integer, Map<Integer, byte[]>> pendingBaseArchives = new HashMap<>();
    private final Map<Integer, Integer> packedRenderAnims = new HashMap<>();

    private FileStore osrsCache;
    private FileStore matrixCache;

    // -------------------------------------------------------------------------
    // Entry point
    // -------------------------------------------------------------------------
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new NpcTransferTool().setVisible(true));
    }

    // -------------------------------------------------------------------------
    // Constructor / UI
    // -------------------------------------------------------------------------
    public NpcTransferTool() {
        super("OSRS 201 → Matrix 718 NPC Transfer Tool");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(750, 600);
        setLocationRelativeTo(null);
        buildUI();
    }

    private void buildUI() {
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        // --- Top: cache paths ---
        JPanel pathPanel = new JPanel(new GridBagLayout());
        pathPanel.setBorder(new TitledBorder("Cache Paths"));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 4);
        gbc.fill = GridBagConstraints.HORIZONTAL;

        gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 0;
        pathPanel.add(new JLabel("OSRS Cache (201):"), gbc);
        gbc.gridx = 1; gbc.weightx = 1;
        osrsCachePath = new JTextField("C:/path/to/osrs201/cache");
        pathPanel.add(osrsCachePath, gbc);
        gbc.gridx = 2; gbc.weightx = 0;
        JButton browseOsrs = new JButton("Browse");
        browseOsrs.addActionListener(e -> browse(osrsCachePath));
        pathPanel.add(browseOsrs, gbc);

        gbc.gridx = 0; gbc.gridy = 1; gbc.weightx = 0;
        pathPanel.add(new JLabel("Matrix Cache:"), gbc);
        gbc.gridx = 1; gbc.weightx = 1;
        matrixCachePath = new JTextField("C:/path/to/matrix/cache");
        pathPanel.add(matrixCachePath, gbc);
        gbc.gridx = 2; gbc.weightx = 0;
        JButton browseMatrix = new JButton("Browse");
        browseMatrix.addActionListener(e -> browse(matrixCachePath));
        pathPanel.add(browseMatrix, gbc);

        // --- Middle: NPC id input ---
        JPanel npcPanel = new JPanel(new GridLayout(2, 1, 4, 4));
        npcPanel.setBorder(new TitledBorder("NPC Transfer"));

        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        row1.add(new JLabel("NPC ID (OSRS):"));
        npcIdField = new JTextField(8);
        row1.add(npcIdField);
        transferAllAssociated = new JCheckBox("Transfer all associated data (models, anims, sequences)", true);
        row1.add(transferAllAssociated);

        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        transferButton = new JButton("Transfer NPC");
        transferButton.addActionListener(this::onTransfer);
        row2.add(transferButton);

        JButton inspectButton = new JButton("Inspect Matrix NPC");
        inspectButton.addActionListener(this::onInspect);
        row2.add(inspectButton);

        JButton dumpButton = new JButton("Dump Matrix Anim Raw");
        dumpButton.addActionListener(this::onDumpRaw);
        row2.add(dumpButton);

        npcPanel.add(row1);
        npcPanel.add(row2);

        // --- Bottom: log ---
        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JPanel logPanel = new JPanel(new BorderLayout(4, 4));
        logPanel.setBorder(new TitledBorder("Log"));
        JScrollPane scroll = new JScrollPane(logArea);
        JButton copyLogButton = new JButton("Copy All");
        copyLogButton.addActionListener(e -> {
            java.awt.datatransfer.StringSelection sel = new java.awt.datatransfer.StringSelection(logArea.getText());
            java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(sel, sel);
        });
        JPanel logHeader = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        logHeader.add(copyLogButton);
        logPanel.add(logHeader, BorderLayout.NORTH);
        logPanel.add(scroll, BorderLayout.CENTER);

        root.add(pathPanel, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(4, 4));
        center.add(npcPanel, BorderLayout.NORTH);
        center.add(logPanel, BorderLayout.CENTER);
        root.add(center, BorderLayout.CENTER);

        setContentPane(root);
    }

    // -------------------------------------------------------------------------
    // Transfer action
    // -------------------------------------------------------------------------
    private void onTransfer(ActionEvent e) {
        transferButton.setEnabled(false);
        logArea.setText("");
        packedModels.clear();
        packedSeqs.clear();
        packedFrameMaps.clear();
        packedFrames.clear();
        packedRenderAnims.clear();
        pendingFrameArchives.clear();
        pendingBaseArchives.clear();

        new Thread(() -> {
            try {
                int npcId = Integer.parseInt(npcIdField.getText().trim());
                log("Opening caches...");
                osrsCache   = new FileStore(osrsCachePath.getText().trim());
                matrixCache = new FileStore(matrixCachePath.getText().trim());
                log("Caches loaded.");

                transferNpc(npcId);

                log("Rewriting reference tables...");
                matrixCache.getIndexes()[18].rewriteTable();
                if (!packedModels.isEmpty())      matrixCache.getIndexes()[7].rewriteTable();
                if (!packedSeqs.isEmpty())        matrixCache.getIndexes()[20].rewriteTable();
                // Flush all buffered frame archives — write framemap (file=0) + frames together
                // Flush framemaps + frames → Index 0
                matrixCache.getIndexes()[0].resetCachedFiles();
                for (Map.Entry<Integer, Map<Integer, byte[]>> entry : pendingFrameArchives.entrySet()) {
                    int archId = entry.getKey();
                    Map<Integer, byte[]> files = entry.getValue();
                    java.util.List<Map.Entry<Integer, byte[]>> fileList = new java.util.ArrayList<>(files.entrySet());
                    for (int fi = 0; fi < fileList.size(); fi++) {
                        Map.Entry<Integer, byte[]> fileEntry = fileList.get(fi);
                        boolean isLast = (fi == fileList.size() - 1);
                        matrixCache.getIndexes()[0].putFile(archId, fileEntry.getKey(), 2,
                                fileEntry.getValue(), null, false, isLast, -1, -1);
                    }
                }
                if (!pendingFrameArchives.isEmpty()) matrixCache.getIndexes()[0].rewriteTable();
                if (!packedRenderAnims.isEmpty()) matrixCache.getIndexes()[2].rewriteTable();

                log("✔ Transfer complete!");
            } catch (NumberFormatException ex) {
                log("ERROR: Invalid NPC ID.");
            } catch (Exception ex) {
                log("ERROR: " + ex.getMessage());
                ex.printStackTrace();
            } finally {
                SwingUtilities.invokeLater(() -> transferButton.setEnabled(true));
            }
        }).start();
    }

    // -------------------------------------------------------------------------
    // Dump Raw: dump raw bytes van een bestaande Matrix sequence/framemap/frame
    // Vul NPC ID in van een bekende NPC met werkende animaties (bijv. 6537 = Mandrith)
    // -------------------------------------------------------------------------
    private void onDumpRaw(ActionEvent e) {
        logArea.setText("");
        new Thread(() -> {
            try {
                int npcId = Integer.parseInt(npcIdField.getText().trim());
                matrixCache = new FileStore(matrixCachePath.getText().trim());
                log("=== Dump Raw Anim data voor Matrix NPC " + npcId + " ===");

                byte[] npcData = matrixCache.getIndexes()[18].getFile(npcId >>> 7, npcId & 0x7f);
                if (npcData == null) { log("NPC niet gevonden"); return; }

                // Manual opcode scan to find renderEmote (opcode 127 = 0x7F)
                int renderEmote = -1;
                store.io.InputStream s = new store.io.InputStream(npcData);
                // Raw scan: find 0x7F byte then read 2 bytes
                byte[] raw = npcData;
                for (int i = 0; i < raw.length - 2; i++) {
                    if ((raw[i] & 0xFF) == 0x7F) {
                        renderEmote = ((raw[i+1] & 0xFF) << 8) | (raw[i+2] & 0xFF);
                        log("renderEmote opcode 0x7F gevonden op offset " + i + " → ID " + renderEmote);
                        break;
                    }
                }
                if (renderEmote == -1) { log("Geen renderEmote (0x7F) gevonden in NPC data"); return; }

                // Read RenderAnim from Index 2 Archive 32
                byte[] raRaw = matrixCache.getIndexes()[2].getFile(RENDER_ARCHIVE, renderEmote);
                if (raRaw == null) { log("RenderAnim " + renderEmote + " niet gevonden in Index 2/32"); return; }
                log("\n--- RenderAnim " + renderEmote + " (" + raRaw.length + " bytes) ---");
                log(toHex(raRaw));

                // Decode to get standAnim
                OsrsRenderAnim ra = new OsrsRenderAnim();
                ra.decode(new InputStream(raRaw));
                log("standAnim=" + ra.standAnim + " walkAnim=" + ra.walkAnim);
                if (ra.standAnim == -1) { log("Geen standAnim"); return; }

                // Read Sequence from Index 20
                byte[] seqRaw = matrixCache.getIndexes()[20].getFile(ra.standAnim >>> 7, ra.standAnim & 0x7f);
                if (seqRaw == null) { log("Sequence " + ra.standAnim + " niet gevonden in Index 20"); return; }
                log("\n--- Sequence " + ra.standAnim + " (" + seqRaw.length + " bytes) ---");
                log(toHex(seqRaw));

                // Decode to get first frameId
                OsrsSequence seq = new OsrsSequence();
                seq.decode(new InputStream(seqRaw));
                if (seq.frameIds == null || seq.frameIds.length == 0) { log("Geen frameIds"); return; }
                int firstFrameId = seq.frameIds[0];
                int archiveId = (firstFrameId >>> 16) & 0xFFFF;
                int fileId    = firstFrameId & 0xFFFF;
                log("Eerste frameId: archive=" + archiveId + " file=" + fileId);

                // Read FrameMap from Index 0
                byte[] fmRaw = matrixCache.getIndexes()[0].getFile(archiveId, 0);
                if (fmRaw == null) { log("FrameMap niet gevonden in Index 0 archive=" + archiveId); return; }
                int fmBC = fmRaw.length >= 2 ? (fmRaw[1] & 0xFF) : -1;
                int fmSC = fmRaw.length >= 4 ? (fmRaw[3] & 0xFF) : -1;
                log("\n--- FrameMap archive=" + archiveId + " file=0 (" + fmRaw.length + " bytes, boneCount=" + fmBC + ", skinCount=" + fmSC + ") ---");
                log(toHex(fmRaw));

                // Scan all indices for the frame — do this regardless of Index 1 result
                log("\n--- Scannen alle indices voor frame archive=" + archiveId + " file=" + fileId + " ---");
                for (int idx = 0; idx < matrixCache.getIndexes().length; idx++) {
                    if (matrixCache.getIndexes()[idx] == null) continue;
                    try {
                        byte[] probe = matrixCache.getIndexes()[idx].getFile(archiveId, fileId);
                        if (probe != null) {
                            log("  GEVONDEN in Index " + idx + " (" + probe.length + " bytes)");
                            log("  " + toHex(probe));
                        }
                    } catch (Exception ex) {}
                }

                // Dump our transferred sequences
                // Dump all sequences referenced by the NPC's renderAnim
                int[] testSeqs = {27191, 27195, 27192, 27193, 27194, 27196};
                for (int ts : testSeqs) {
                    int tsArc = ts >>> 7, tsFile = ts & 0x7f;
                    byte[] tsData = matrixCache.getIndexes()[20].getFile(tsArc, tsFile);
                    log("\n--- Sequence " + ts + " in Matrix Index 20 arc=" + tsArc + " file=" + tsFile + " ---");
                    if (tsData == null) { log("  NIET GEVONDEN"); continue; }
                    log("  " + tsData.length + " bytes: " + toHex(tsData));
                    // Decode first frameId
                    OsrsSequence tsSeq = new OsrsSequence();
                    tsSeq.decode(new InputStream(tsData));
                    if (tsSeq.frameIds != null && tsSeq.frameIds.length > 0) {
                        int fid = tsSeq.frameIds[0];
                        int farc = (fid >>> 16) & 0xFFFF, ffile = fid & 0xFFFF;
                        log("  First frameId=" + fid + " arc=" + farc + " file=" + ffile);
                        byte[] fmData = matrixCache.getIndexes()[0].getFile(farc, 0);
                        byte[] frData = matrixCache.getIndexes()[0].getFile(farc, ffile);
                        log("  FrameMap in Matrix Index 0: " + (fmData!=null ? fmData.length+"b "+toHex(fmData).substring(0,Math.min(48,toHex(fmData).length())) : "NIET GEVONDEN"));
                        log("  Frame in Matrix Index 0: " + (frData!=null ? frData.length+"b "+toHex(frData).substring(0,Math.min(48,toHex(frData).length())) : "NIET GEVONDEN"));
                    } else { log("  Geen frameIds!"); }
                }

                // Dump our Sulphur Lizard framemaps and frames for comparison
                log("\n--- Onze FrameMap archive=22255 (idle) in Matrix Index 0 ---");
                byte[] ourFm1 = matrixCache.getIndexes()[0].getFile(22255, 0);
                log(ourFm1 != null ? "(" + ourFm1.length + " bytes)\n" + toHex(ourFm1) : "NIET GEVONDEN");

                log("\n--- Onze FrameMap archive=22254 (walk) in Matrix Index 0 ---");
                byte[] ourFm2 = matrixCache.getIndexes()[0].getFile(22254, 0);
                log(ourFm2 != null ? "(" + ourFm2.length + " bytes)\n" + toHex(ourFm2) : "NIET GEVONDEN");

                log("\n--- Vergelijk: Matrix FrameMap archive=3502 (Nex, werkend) ---");
                byte[] nexFm = matrixCache.getIndexes()[0].getFile(3502, 0);
                log(nexFm != null ? "(" + nexFm.length + " bytes)\n" + toHex(nexFm) : "NIET GEVONDEN");

                log("\n--- Onze Frame archive=22255 file=2 ---");
                byte[] ourFr1 = matrixCache.getIndexes()[0].getFile(22255, 2);
                log(ourFr1 != null ? "(" + ourFr1.length + " bytes)\n" + toHex(ourFr1) : "NIET GEVONDEN");

                log("\n--- Vergelijk: Matrix Frame archive=3502 file=170 (Nex, werkend) ---");
                byte[] nexFr = matrixCache.getIndexes()[0].getFile(3502, 170);
                log(nexFr != null ? "(" + nexFr.length + " bytes)\n" + toHex(nexFr) : "NIET GEVONDEN");

            } catch (Exception ex) {
                log("ERROR: " + ex.getMessage());
                ex.printStackTrace();
            }
        }).start();
    }

    private String toHex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < data.length; i++) {
            if (i > 0 && i % 16 == 0) sb.append("\n");
            sb.append(String.format("%02X ", data[i] & 0xFF));
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Inspect: dump framemap bytes van een bestaande Matrix NPC (voor vergelijking)
    // -------------------------------------------------------------------------
    private void onInspect(ActionEvent e) {
        logArea.setText("");
        new Thread(() -> {
            try {
                int npcId = Integer.parseInt(npcIdField.getText().trim());
                matrixCache = new FileStore(matrixCachePath.getText().trim());
                log("=== Inspecting Matrix NPC " + npcId + " ===");

                // Lees NPC definitie
                byte[] npcData = matrixCache.getIndexes()[18].getFile(npcId >>> 7, npcId & 0x7f);
                if (npcData == null) { log("NPC niet gevonden"); return; }

                // Dump raw bytes
                StringBuilder rawHex = new StringBuilder("Raw NPC bytes: ");
                for (int i = 0; i < npcData.length; i++)
                    rawHex.append(String.format("%02X ", npcData[i] & 0xFF));
                log(rawHex.toString());
                log("Data length: " + npcData.length);

                // Dump all opcodes manually
                log("--- Opcode dump ---");
                store.io.InputStream rawStream = new store.io.InputStream(npcData);
                for (;;) {
                    int op = rawStream.readUnsignedByte();
                    if (op == 0) { log("  opcode 0 (end)"); break; }
                    // Read next 2 bytes as hint (won't be fully accurate but useful)
                    int b1 = rawStream.readUnsignedByte();
                    int b2 = rawStream.readUnsignedByte();
                    log("  opcode " + op + " (0x" + Integer.toHexString(op) + ") → " + b1 + " " + b2 + " (0x" + Integer.toHexString(b1) + " 0x" + Integer.toHexString(b2) + ") value=" + ((b1<<8)|b2));
                    // We break after each since we're not properly skipping variable-length data
                    break;
                }

                // Decode with our decoder
                OsrsNpcDefinition def = new OsrsNpcDefinition();
                def.decode(new InputStream(npcData));
                log("--- Decoded ---");
                log("Naam: " + def.name);
                log("RenderEmote: " + def.renderEmote);
                log("IdleAnim: " + def.idleAnimation);
                log("WalkAnim: " + def.walkAnimation);

                // Check renderAnim in Matrix Index 2 Archive 32
                if (def.renderEmote != -1) {
                    log("--- RenderAnim " + def.renderEmote + " in Matrix ---");
                    byte[] raData = matrixCache.getIndexes()[2].getFile(RENDER_ARCHIVE, def.renderEmote);
                    if (raData == null) {
                        log("  NIET GEVONDEN in Index 2 Archive " + RENDER_ARCHIVE);
                    } else {
                        log("  Gevonden! (" + raData.length + " bytes)");
                        StringBuilder raHex = new StringBuilder();
                        for (byte b : raData) raHex.append(String.format("%02X ", b & 0xFF));
                        log("  " + raHex);

                        // Decode it
                        OsrsRenderAnim ra = new OsrsRenderAnim();
                        ra.decode(new InputStream(raData));
                        log("  standAnim=" + ra.standAnim + " walkAnim=" + ra.walkAnim);

                        // Check sequence in Matrix Index 20
                        if (ra.standAnim != -1) {
                            byte[] seqData = matrixCache.getIndexes()[20].getFile(ra.standAnim >>> 7, ra.standAnim & 0x7f);
                            log("  Sequence " + ra.standAnim + " in Index 20: " + (seqData != null ? seqData.length + " bytes" : "NIET GEVONDEN"));
                            if (seqData != null) {
                                OsrsSequence seq = new OsrsSequence();
                                seq.decode(new InputStream(seqData));
                                if (seq.frameIds != null && seq.frameIds.length > 0) {
                                    int fid = seq.frameIds[0];
                                    int arch = (fid >>> 16) & 0xFFFF;
                                    int file = fid & 0xFFFF;
                                    log("  Eerste frame: archive=" + arch + " file=" + file);
                                    byte[] fmData = matrixCache.getIndexes()[0].getFile(arch, 0);
                                    byte[] frData = matrixCache.getIndexes()[0].getFile(arch, file);
                                    log("  FrameMap in Index 0: " + (fmData != null ? fmData.length + " bytes" : "NIET GEVONDEN"));
                                    log("  Frame in Index 1: " + (frData != null ? frData.length + " bytes" : "NIET GEVONDEN"));
                                }
                            }
                        }
                    }
                }

                if (def.renderEmote == -1 && def.idleAnimation == -1) { log("Geen animatie gevonden"); }





            } catch (Exception ex) {
                log("ERROR: " + ex.getMessage());
                ex.printStackTrace();
            }
        }).start();
    }

    // -------------------------------------------------------------------------
    // NPC
    // -------------------------------------------------------------------------
    private void transferNpc(int osrsNpcId) throws IOException {
        log("--- Transferring NPC " + osrsNpcId + " ---");

        // Clear caches so every transfer starts fresh (prevents stale data from old converter runs)
        packedModels.clear();
        packedSeqs.clear();
        packedFrameMaps.clear();
        packedFrames.clear();
        pendingFrameArchives.clear();
        pendingBaseArchives.clear();

        log("OSRS cache heeft " + osrsCache.getIndexes().length + " indices");
        for (int i = 0; i < osrsCache.getIndexes().length; i++) {
            if (osrsCache.getIndexes()[i] != null)
                log("  Index " + i + " bestaat");
        }

        // OSRS revision 201: Index 2, Archive 9 voor NPCs
        byte[] data = osrsCache.getIndexes()[2].getFile(9, osrsNpcId);

        if (data == null) {
            log("ERROR: NPC " + osrsNpcId + " not found in OSRS cache.");
            return;
        }

        OsrsNpcDefinition def = new OsrsNpcDefinition();
        def.decode(new InputStream(data));

        // Debug: dump eerste 30 bytes raw
        StringBuilder hex = new StringBuilder("  Raw bytes: ");
        for (int i = 0; i < Math.min(30, data.length); i++)
            hex.append(String.format("%02X ", data[i] & 0xFF));
        log(hex.toString());
        log("  Data length: " + data.length);

        log("  NPC name: " + def.name);
        log("  Model IDs: " + (def.modelIds != null ? def.modelIds.length + " models, eerste: " + def.modelIds[0] : "geen"));
        log("  RenderEmote: " + def.renderEmote);
        log("  IdleAnimation: " + def.idleAnimation);
        log("  WalkAnimation: " + def.walkAnimation);

        if (transferAllAssociated.isSelected()) {
            // Transfer models
            if (def.modelIds != null) {
                for (int modelId : def.modelIds) {
                    if (modelId != -1) transferModel(modelId);
                }
            }
            // Transfer chathead models
            if (def.chatheadModelIds != null) {
                for (int modelId : def.chatheadModelIds) {
                    if (modelId != -1) transferModel(modelId);
                }
            }
            // Transfer render anim → sequences → frames
            if (def.renderEmote != -1) {
                transferRenderAnim(def.renderEmote);
            } else {
                // Rev201 NPCs store anims directly via opcodes 13/14, not via renderEmote (opcode 127).
                // Matrix 718 expects a renderEmote (opcode 127) pointing to a RenderAnim.
                // We create a synthetic RenderAnim in the Matrix cache that points to the transferred sequences.
                int matrixIdle = -1;
                int matrixWalk = -1;
                if (def.idleAnimation != -1) {
                    matrixIdle = transferSequence(def.idleAnimation);
                }
                if (def.walkAnimation != -1) {
                    matrixWalk = (def.walkAnimation == def.idleAnimation)
                            ? matrixIdle
                            : transferSequence(def.walkAnimation);
                }

                // Build a synthetic RenderAnim
                OsrsRenderAnim synth = new OsrsRenderAnim();
                synth.standAnim   = matrixIdle;
                synth.walkAnim    = matrixWalk != -1 ? matrixWalk : matrixIdle;
                synth.runAnim     = matrixWalk != -1 ? matrixWalk : matrixIdle;
                synth.rotate180   = matrixIdle;
                synth.rotateLeft  = matrixIdle;
                synth.rotateRight = matrixIdle;
                synth.standTurn   = matrixIdle;

                // Find next free RenderAnim ID in Matrix Index 2 Archive 32
                int matrixRenderAnimId = getNextFreeRenderAnimId();
                byte[] renderAnimEncoded = synth.encode();
                matrixCache.getIndexes()[2].putFile(RENDER_ARCHIVE, matrixRenderAnimId, renderAnimEncoded);
                log("  Synthetic RenderAnim → Matrix ID " + matrixRenderAnimId);

                // Register so rewriteTable gets called for Index 2
                packedRenderAnims.put(-matrixRenderAnimId, matrixRenderAnimId);

                // Set renderEmote so it gets written as opcode 127
                def.renderEmote   = matrixRenderAnimId;
                // Clear direct anim fields so they don't get encoded as opcodes 13/14
                def.idleAnimation = -1;
                def.walkAnimation = -1;
            }
        }

        // Remap all IDs in the definition to their new Matrix IDs
        OsrsNpcDefinition remapped = remapNpc(def);

        // Find next free NPC id in Matrix cache
        int matrixNpcId = getNextFreeNpcId();

        // Encode remapped definition and pack into Matrix cache
        byte[] encoded = remapped.encode();
        matrixCache.getIndexes()[18].putFile(
                matrixNpcId >>> BITS_NPC,
                matrixNpcId & 0x7f,
                encoded);

        log("✔ NPC " + osrsNpcId + " → Matrix NPC " + matrixNpcId + " (" + def.name + ")");
    }

    // -------------------------------------------------------------------------
    // Model
    // -------------------------------------------------------------------------
    private int transferModel(int osrsModelId) throws IOException {
        if (packedModels.containsKey(osrsModelId))
            return packedModels.get(osrsModelId);

        byte[] data = osrsCache.getIndexes()[7].getFile(osrsModelId, 0);
        if (data == null) {
            log("  WARN: Model " + osrsModelId + " not found in OSRS cache.");
            return -1;
        }

        int matrixModelId = osrsModelId + MODEL_OFFSET;
        matrixCache.getIndexes()[7].putFile(matrixModelId, 0, data);
        packedModels.put(osrsModelId, matrixModelId);
        log("  Model " + osrsModelId + " → " + matrixModelId);
        return matrixModelId;
    }

    // -------------------------------------------------------------------------
    // RenderAnim (Index 2 Archive 32)
    // -------------------------------------------------------------------------
    private int transferRenderAnim(int osrsRenderAnimId) throws IOException {
        if (packedRenderAnims.containsKey(osrsRenderAnimId))
            return packedRenderAnims.get(osrsRenderAnimId);

        byte[] data = osrsCache.getIndexes()[2].getFile(13, osrsRenderAnimId);
        if (data == null) {
            log("  WARN: RenderAnim " + osrsRenderAnimId + " not found.");
            return -1;
        }

        OsrsRenderAnim renderAnim = new OsrsRenderAnim();
        renderAnim.decode(new InputStream(data));

        if (transferAllAssociated.isSelected()) {
            if (renderAnim.walkAnim    != -1) transferSequence(renderAnim.walkAnim);
            if (renderAnim.runAnim     != -1) transferSequence(renderAnim.runAnim);
            if (renderAnim.standAnim   != -1) transferSequence(renderAnim.standAnim);
            if (renderAnim.rotate180   != -1) transferSequence(renderAnim.rotate180);
            if (renderAnim.rotateLeft  != -1) transferSequence(renderAnim.rotateLeft);
            if (renderAnim.rotateRight != -1) transferSequence(renderAnim.rotateRight);
            if (renderAnim.standTurn   != -1) transferSequence(renderAnim.standTurn);
            if (renderAnim.extraAnims  != null) {
                for (int animId : renderAnim.extraAnims) {
                    if (animId != -1) transferSequence(animId);
                }
            }
        }

        OsrsRenderAnim remapped = remapRenderAnim(renderAnim);
        byte[] encoded = remapped.encode();

        int matrixId = osrsRenderAnimId + RENDER_ANIM_OFFSET;
        matrixCache.getIndexes()[2].putFile(RENDER_ARCHIVE, matrixId, encoded);
        packedRenderAnims.put(osrsRenderAnimId, matrixId);
        log("  RenderAnim " + osrsRenderAnimId + " → " + matrixId);
        return matrixId;
    }

    // -------------------------------------------------------------------------
    // Sequence (Animation) — Index 20
    // -------------------------------------------------------------------------
    private int transferSequence(int osrsSeqId) throws IOException {
        if (packedSeqs.containsKey(osrsSeqId))
            return packedSeqs.get(osrsSeqId);

        // OSRS rev201: sequences in CONFIGS (Index 2), archive 12, file = seqId
        byte[] data = osrsCache.getIndexes()[2].getFile(12, osrsSeqId);
        if (data != null) log("  [Seq] Gelezen uit Index 2/Archive 12");
        if (data == null) {
            log("  WARN: Sequence " + osrsSeqId + " niet gevonden.");
            return -1;
        }

        OsrsSequence seq = new OsrsSequence();
        seq.decode(new InputStream(data));

        if (transferAllAssociated.isSelected() && seq.frameIds != null) {
            for (int frameId : seq.frameIds) {
                if (frameId != -1) {
                    int frameMapId = frameId >> 16;
                    transferFrameMap(frameMapId);
                    transferFrame(frameId);
                }
            }
        }

        OsrsSequence remapped = remapSequence(seq);
        byte[] encoded = remapped.encode();

        int matrixSeqId = osrsSeqId + SEQS_OFFSET;
        matrixCache.getIndexes()[20].putFile(
                matrixSeqId >>> BITS_SEQ,
                matrixSeqId & 0x7f,
                encoded);
        packedSeqs.put(osrsSeqId, matrixSeqId);
        log("  Sequence " + osrsSeqId + " → " + matrixSeqId);
        return matrixSeqId;
    }

    // -------------------------------------------------------------------------
    // -------------------------------------------------------------------------
    // OSRS v6/v7 → Matrix v1 anim data converter
    // OSRS stores bone types and skin mappings as bytes; Matrix uses shorts
    // -------------------------------------------------------------------------


    /**
     * Converts OSRS framemap data to Matrix 718 client format.
     * Reads bone types from OSRS Index 0 (v6 LE shorts), skin mappings from OSRS Index 1 (BaseDefinition).
     * Output: version=1, boneCount, unk, skinCount, boneCount BE shorts, skinCount BE shorts, floatBytes
     */
    private byte[] convertFrameMap(byte[] v6data, byte[] baseData) {
        if (v6data == null || v6data.length < 4) return v6data;
        int version = v6data[0] & 0xFF;
        if (version == 0 || version == 1) return v6data;

        int unkByte = v6data[3] & 0xFF;
        int maxShorts = (v6data.length - 4) / 2;

        // Read bone types from v6 LE shorts (values <= 7)
        java.util.List<Integer> boneTypes = new java.util.ArrayList<>();
        int floatStart = 4 + maxShorts * 2;
        for (int i = 0; i < maxShorts; i++) {
            int lo = v6data[4 + i*2] & 0xFF;
            int hi = v6data[4 + i*2 + 1] & 0xFF;
            int val = lo | (hi << 8);
            if (val <= 7) boneTypes.add(val);
            else { floatStart = 4 + i * 2; break; }
        }

        // Read skin->bone mappings from BaseDefinition (OSRS Index 1)
        // Format: [count][transformations x count][skinLengths x count][skinData]
        java.util.List<Integer> skinMappings = new java.util.ArrayList<>();
        if (baseData != null && baseData.length >= 1) {
            int pos = 0;
            int count = baseData[pos++] & 0xFF;
            if (baseData.length >= 1 + count + count) {
                pos += count; // skip transformations
                int[] skinLengths = new int[count];
                for (int i = 0; i < count; i++) skinLengths[i] = baseData[pos++] & 0xFF;
                for (int i = 0; i < count; i++)
                    for (int j = 0; j < skinLengths[i]; j++)
                        skinMappings.add(baseData[pos++] & 0xFF);
            }
        }

        byte[] floatData = new byte[v6data.length - floatStart];
        System.arraycopy(v6data, floatStart, floatData, 0, floatData.length);

        // Matrix 718 client format: header + boneCount BYTES + skinCount BYTES + float data
        // (NOT shorts - confirmed from Nex reference framemap analysis)
        java.io.ByteArrayOutputStream bout = new java.io.ByteArrayOutputStream();
        bout.write(1);                           // version
        bout.write(boneTypes.size());            // boneCount
        bout.write(unkByte);                     // unk
        bout.write(skinMappings.size() & 0xFF);  // skinCount
        for (int bt : boneTypes) bout.write(bt & 0xFF);   // bone type bytes
        for (int sm : skinMappings) bout.write(sm & 0xFF); // skin mapping bytes
        try { bout.write(floatData); } catch (Exception e) {}
        return bout.toByteArray();
    }

    /**
     * Converts OSRS v6 frame to Matrix 718 client format.
     * Frame format = same header as framemap (version=1, boneCount, unk, skinCount)
     * followed by boneCount BE shorts (active bone types) and float/transform data.
     * skinCount is patched from the already-converted framemap header.
     */
    private byte[] convertFrameData(byte[] v6data, byte[] convertedFrameMap) {
        if (v6data == null || v6data.length < 4) return v6data;
        int version = v6data[0] & 0xFF;
        if (version == 0 || version == 1) return v6data;

        int unkByte = v6data[3] & 0xFF;
        int maxShorts = (v6data.length - 4) / 2;

        // Read bone types from v6 LE shorts
        java.util.List<Integer> boneTypes = new java.util.ArrayList<>();
        int floatStart = 4 + maxShorts * 2;
        for (int i = 0; i < maxShorts; i++) {
            int lo = v6data[4 + i*2] & 0xFF;
            int hi = v6data[4 + i*2 + 1] & 0xFF;
            int val = lo | (hi << 8);
            if (val <= 7) boneTypes.add(val);
            else { floatStart = 4 + i * 2; break; }
        }

        byte[] floatData = new byte[v6data.length - floatStart];
        System.arraycopy(v6data, floatStart, floatData, 0, floatData.length);

        // Get skinCount from the already-converted framemap header (byte[3])
        int skinCount = (convertedFrameMap != null && convertedFrameMap.length >= 4)
                ? (convertedFrameMap[3] & 0xFF) : 0;

        // Matrix 718 client format: header + boneCount BYTES + float data
        java.io.ByteArrayOutputStream bout = new java.io.ByteArrayOutputStream();
        bout.write(1);                      // version
        bout.write(boneTypes.size());       // boneCount
        bout.write(unkByte);               // unk
        bout.write(skinCount);             // skinCount (copied from framemap)
        for (int bt : boneTypes) bout.write(bt & 0xFF);  // bone type bytes
        try { bout.write(floatData); } catch (Exception e) {}
        return bout.toByteArray();
    }

    // FrameMap (Index 0)
    // -------------------------------------------------------------------------
    private int transferFrameMap(int osrsFrameMapId) throws IOException {
        if (packedFrameMaps.containsKey(osrsFrameMapId))
            return packedFrameMaps.get(osrsFrameMapId);

        // Rev201: FrameMap from Index 0, archive=frameMapId, file=0
        byte[] data = osrsCache.getIndexes()[0].getFile(osrsFrameMapId, 0);
        if (data == null) {
            log("  WARN: FrameMap " + osrsFrameMapId + " niet gevonden.");
            return -1;
        }

        // Skin->bone mappings are in Index 1, same archive, file=0 (v15 format)
        // These are single bytes: each byte = bone index for that skin vertex group
        byte[] skinData = null;
        if (osrsCache.getIndexes().length > 1 && osrsCache.getIndexes()[1] != null) {
            skinData = osrsCache.getIndexes()[1].getFile(osrsFrameMapId, 0);
        }

        // Convert OSRS base (Index 1) → Matrix base format using BaseDefinition logic
        // skinData from Index 1 IS the complete base definition (not Index 0)
        if (skinData == null) {
            log("  WARN: No base data (Index 1) for framemap " + osrsFrameMapId + " — converting without skin mappings");
        }
        // data already read from Index 0 above; skinData from Index 1 has skin mappings
        // (data is the v6 framemap; skinData is the BaseDefinition with skin->bone mappings)
        data = convertFrameMap(data, skinData); // skinData may be null → skinCount=0
        log("  [FrameMap] converted (" + data.length + " bytes, boneCount=" + (data.length>=2?(data[1]&0xFF):0) + " skinCount=" + (data.length>=4?(data[3]&0xFF):0) + ")");

        int matrixId = osrsFrameMapId + BASE_OFFSET;
        pendingFrameArchives.computeIfAbsent(matrixId, k -> new HashMap<>()).put(0, data);
        packedFrameMaps.put(osrsFrameMapId, matrixId);
        log("  FrameMap " + osrsFrameMapId + " → " + matrixId + " (" + data.length + " bytes)");
        return matrixId;
    }

    // -------------------------------------------------------------------------
    // Frame (Index 1)
    // -------------------------------------------------------------------------
    private int transferFrame(int osrsFrameId) throws IOException {
        if (packedFrames.containsKey(osrsFrameId))
            return packedFrames.get(osrsFrameId);

        int archiveId = (osrsFrameId >>> 16) & 0xFFFF;
        int fileId    = osrsFrameId & 0xFFFF;

        // Rev201: Frames zitten in Index 0, archive=archiveId, file=fileId
        byte[] data = osrsCache.getIndexes()[0].getFile(archiveId, fileId);
        if (data == null) {
            log("  WARN: Frame archiveId=" + archiveId + " fileId=" + fileId + " niet gevonden.");
            return -1;
        }

        // Convert OSRS frame using proper FrameDefinition decode+encode
        int matrixArchiveId = archiveId + FRAMES_OFFSET;

        byte[] convertedFM = pendingFrameArchives.containsKey(matrixArchiveId)
                && pendingFrameArchives.get(matrixArchiveId).containsKey(0)
                ? pendingFrameArchives.get(matrixArchiveId).get(0) : null;
        data = convertFrameData(data, convertedFM);
        log("  [Frame] converted (archive=" + archiveId + " file=" + fileId + ", " + data.length + "b)");
        pendingFrameArchives.computeIfAbsent(matrixArchiveId, k -> new HashMap<>()).put(fileId, data);
        int matrixFrameId = (int)(((long) matrixArchiveId << 16) | (fileId & 0xFFFFL));
        packedFrames.put(osrsFrameId, matrixFrameId);
        int dbgOsrsArch = (osrsFrameId >>> 16) & 0xFFFF;
        int dbgOsrsFile = osrsFrameId & 0xFFFF;
        int dbgMatArch  = (matrixFrameId >>> 16) & 0xFFFF;
        log("  Frame archive=" + dbgOsrsArch + " file=" + dbgOsrsFile + " → archive=" + dbgMatArch + " file=" + dbgOsrsFile);
        return matrixFrameId;
    }

    // -------------------------------------------------------------------------
    // ID remappers
    // -------------------------------------------------------------------------
    private OsrsNpcDefinition remapNpc(OsrsNpcDefinition def) {
        OsrsNpcDefinition r = def.copy();
        if (r.modelIds != null) {
            for (int i = 0; i < r.modelIds.length; i++) {
                if (r.modelIds[i] != -1)
                    r.modelIds[i] = packedModels.getOrDefault(r.modelIds[i], r.modelIds[i] + MODEL_OFFSET);
            }
        }
        if (r.chatheadModelIds != null) {
            for (int i = 0; i < r.chatheadModelIds.length; i++) {
                if (r.chatheadModelIds[i] != -1)
                    r.chatheadModelIds[i] = packedModels.getOrDefault(r.chatheadModelIds[i], r.chatheadModelIds[i] + MODEL_OFFSET);
            }
        }
        if (r.renderEmote != -1)
            r.renderEmote = packedRenderAnims.getOrDefault(r.renderEmote, r.renderEmote + RENDER_ANIM_OFFSET);
        return r;
    }

    private OsrsRenderAnim remapRenderAnim(OsrsRenderAnim r) {
        OsrsRenderAnim out = r.copy();
        if (out.walkAnim    != -1) out.walkAnim    = packedSeqs.getOrDefault(out.walkAnim,    out.walkAnim    + SEQS_OFFSET);
        if (out.runAnim     != -1) out.runAnim     = packedSeqs.getOrDefault(out.runAnim,     out.runAnim     + SEQS_OFFSET);
        if (out.standAnim   != -1) out.standAnim   = packedSeqs.getOrDefault(out.standAnim,   out.standAnim   + SEQS_OFFSET);
        if (out.rotate180   != -1) out.rotate180   = packedSeqs.getOrDefault(out.rotate180,   out.rotate180   + SEQS_OFFSET);
        if (out.rotateLeft  != -1) out.rotateLeft  = packedSeqs.getOrDefault(out.rotateLeft,  out.rotateLeft  + SEQS_OFFSET);
        if (out.rotateRight != -1) out.rotateRight = packedSeqs.getOrDefault(out.rotateRight, out.rotateRight + SEQS_OFFSET);
        if (out.standTurn   != -1) out.standTurn   = packedSeqs.getOrDefault(out.standTurn,   out.standTurn   + SEQS_OFFSET);
        if (out.extraAnims  != null) {
            for (int i = 0; i < out.extraAnims.length; i++) {
                if (out.extraAnims[i] != -1)
                    out.extraAnims[i] = packedSeqs.getOrDefault(out.extraAnims[i], out.extraAnims[i] + SEQS_OFFSET);
            }
        }
        return out;
    }

    private OsrsSequence remapSequence(OsrsSequence seq) {
        OsrsSequence out = seq.copy();
        if (out.frameIds != null) {
            for (int i = 0; i < out.frameIds.length; i++) {
                if (out.frameIds[i] != -1)
                    out.frameIds[i] = packedFrames.getOrDefault(out.frameIds[i], remapFrameId(out.frameIds[i]));
            }
        }
        return out;
    }

    private int remapFrameId(int osrsFrameId) {
        int archiveId = (osrsFrameId >>> 16) & 0xFFFF;
        int fileId    = osrsFrameId & 0xFFFF;
        int newArchive = archiveId + FRAMES_OFFSET;
        // Use long to avoid signed int overflow before shifting
        return (int)(((long) newArchive << 16) | (fileId & 0xFFFFL));
    }

    // -------------------------------------------------------------------------
    // Next free RenderAnim id in Matrix Index 2 Archive 32
    // -------------------------------------------------------------------------
    private int getNextFreeRenderAnimId() {
        try {
            int last = matrixCache.getIndexes()[2].getLastFileId(RENDER_ARCHIVE);
            return last + 1;
        } catch (Exception e) {
            return 10000; // safe fallback
        }
    }

    // -------------------------------------------------------------------------
    // Next free NPC id in Matrix cache
    // -------------------------------------------------------------------------
    private int getNextFreeNpcId() {
        int lastArchiveId = matrixCache.getIndexes()[18].getLastArchiveId();
        int lastFileId    = matrixCache.getIndexes()[18].getLastFileId(lastArchiveId);
        int lastNpcId     = (lastArchiveId << BITS_NPC) + lastFileId;
        return lastNpcId + 1;
    }

    // -------------------------------------------------------------------------
    // Browse helper
    // -------------------------------------------------------------------------
    private void browse(JTextField field) {
        JFileChooser chooser = new JFileChooser(field.getText());
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
            field.setText(chooser.getSelectedFile().getAbsolutePath());
    }

    // -------------------------------------------------------------------------
    // Logging
    // -------------------------------------------------------------------------
    private void log(String msg) {
        SwingUtilities.invokeLater(() -> {
            logArea.append(msg + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
        System.out.println(msg);
    }

    // =========================================================================
    // Inner classes: OSRS definition decoders/encoders
    // =========================================================================

    // -------------------------------------------------------------------------
    // OsrsNpcDefinition — decodes OSRS NPC, encodes for Matrix 718
    // -------------------------------------------------------------------------
    static class OsrsNpcDefinition {
        public String   name             = "null";
        public int[]    modelIds;
        public int[]    chatheadModelIds;
        public int      size             = 1;
        public int      renderEmote      = -1;
        public int      combatLevel      = -1;
        public int      headIcon         = -1;  // opcode 102
        public int      rotation         = -1;  // opcode 103
        public boolean  visible          = true;
        public short[]  originalColors;
        public short[]  modifiedColors;
        public int      lightModifier    = 0;
        public int      shadowModifier   = 0;
        public String[] options          = new String[5];
        public int      varbitId         = -1;
        public int      varpId           = -1;
        public int[]    transforms;
        public HashMap<Integer, Object> params;

        // Fields decoded but stored raw for re-encoding (not remapped)
        // idleAnimation, walkAnimation — decoded from opcodes 13/14, remapped and re-encoded explicitly
        public int      idleAnimation    = -1;  // opcode 13 — remapped to Matrix sequence ID
        public int      walkAnimation    = -1;  // opcode 14 — remapped to Matrix sequence ID

        // Raw leftover opcodes stored as-is for re-encoding
        private final java.util.List<int[]>  rawOpcodeBytes = new java.util.ArrayList<>();
        private final java.util.List<byte[]> rawOpcodeData  = new java.util.ArrayList<>();

        public void decode(InputStream stream) {
            for (;;) {
                int opcode = stream.readUnsignedByte();
                if (opcode == 0) break;
                System.out.println("  Opcode: " + opcode);
                readValues(stream, opcode);
            }
        }

        private void readValues(InputStream stream, int opcode) {
            if (opcode == 1) {
                int count = stream.readUnsignedByte();
                modelIds = new int[count];
                for (int i = 0; i < count; i++) {
                    modelIds[i] = stream.readUnsignedShort();
                    if (modelIds[i] == 65535) modelIds[i] = -1;
                }
            } else if (opcode == 2) {
                name = stream.readString();
            } else if (opcode == 12) {
                size = stream.readUnsignedByte();
            } else if (opcode == 40) {
                int count = stream.readUnsignedByte();
                originalColors = new short[count];
                modifiedColors = new short[count];
                for (int i = 0; i < count; i++) {
                    originalColors[i] = (short) stream.readUnsignedShort();
                    modifiedColors[i] = (short) stream.readUnsignedShort();
                }
            } else if (opcode >= 30 && opcode < 35) {
                options[opcode - 30] = stream.readString();
                if ("Hidden".equalsIgnoreCase(options[opcode - 30]))
                    options[opcode - 30] = null;
            } else if (opcode == 93) {
                visible = false;
            } else if (opcode == 95) {
                combatLevel = stream.readUnsignedShort();
            } else if (opcode == 100) {
                lightModifier = stream.readByte();
            } else if (opcode == 101) {
                shadowModifier = stream.readByte() * 5;
            } else if (opcode == 102) {
                // headIcon — opcode 102 in OSRS, NOT 103!
                headIcon = stream.readUnsignedShort();
            } else if (opcode == 103) {
                // rotation
                rotation = stream.readUnsignedShort();
            } else if (opcode == 127) {
                renderEmote = stream.readUnsignedShort();
                if (renderEmote == 65535) renderEmote = -1;
            } else if (opcode == 106 || opcode == 118) {
                varbitId = stream.readUnsignedShort();
                if (varbitId == 65535) varbitId = -1;
                varpId = stream.readUnsignedShort();
                if (varpId == 65535) varpId = -1;
                int extra = -1;
                if (opcode == 118) {
                    extra = stream.readUnsignedShort();
                    if (extra == 65535) extra = -1;
                }
                int count = stream.readUnsignedByte();
                transforms = new int[count + 2];
                for (int i = 0; i <= count; i++) {
                    transforms[i] = stream.readUnsignedShort();
                    if (transforms[i] == 65535) transforms[i] = -1;
                }
                transforms[count + 1] = extra;
            } else if (opcode == 249) {
                int count = stream.readUnsignedByte();
                params = new HashMap<>(count);
                for (int i = 0; i < count; i++) {
                    boolean isString = stream.readUnsignedByte() == 1;
                    int key = stream.read24BitUnsignedInteger();
                    params.put(key, isString ? stream.readString() : stream.readInt());
                }
            } else {
                storeRaw(stream, opcode);
            }
        }

        /**
         * Stores opcodes we don't specifically remap so they survive round-trip.
         *
         * KEY FIXES compared to original:
         *   opcode 13  = idleAnimation    → 2 bytes  (was 10 bytes — BUG ROOT CAUSE!)
         *   opcode 14  = walkAnimation    → 2 bytes  (was missing)
         *   opcode 15  = anInt2165        → 2 bytes  (was missing)
         *   opcode 16  = anInt2189        → 2 bytes  (was missing)
         *   opcode 17  = walk+3 anims     → 8 bytes  (was missing)
         *   opcode 41  = retexture array  → variable (was missing)
         *   opcode 60  = chatHeads array  → variable (was missing)
         *   opcode 102 = headIcon         → 2 bytes  (was missing — confused with 103)
         *   opcode 107 = clickable flag   → 0 bytes  (was 2 bytes — BUG!)
         */
        private void storeRaw(InputStream stream, int opcode) {
            byte[] data;
            switch (opcode) {
                // ---- Animation opcodes (FIXED) ----
                case 13:  // idleAnimation — WAS 10 BYTES, NOW CORRECT 2 BYTES
                    idleAnimation = stream.readUnsignedShort();
                    // NOT stored in rawOpcodeData — re-encoded explicitly in encode() so remapped ID is used
                    return;
                case 14:  // walkAnimation — ADDED
                    walkAnimation = stream.readUnsignedShort();
                    // NOT stored in rawOpcodeData — re-encoded explicitly in encode() so remapped ID is used
                    return;
                case 15:  // anInt2165 — ADDED
                    data = readBytes(stream, 2);
                    break;
                case 16:  // anInt2189 — ADDED
                    data = readBytes(stream, 2);
                    break;
                case 17:  // walkAnim + rotate180 + rotateRight + rotateLeft — ADDED (4 shorts = 8 bytes)
                    data = readBytes(stream, 8);
                    break;

                // ---- Texture recolor (ADDED) ----
                case 41: { // retextureToFind / retextureToReplace array
                    int count = stream.readUnsignedByte();
                    byte[] arr = new byte[1 + count * 4];
                    arr[0] = (byte) count;
                    for (int i = 1; i < arr.length; i++)
                        arr[i] = (byte) stream.readUnsignedByte();
                    data = arr;
                    break;
                }

                // ---- ChatHeads array (ADDED) ----
                case 60: { // chatHeads
                    int count = stream.readUnsignedByte();
                    byte[] arr = new byte[1 + count * 2];
                    arr[0] = (byte) count;
                    for (int i = 1; i < arr.length; i++)
                        arr[i] = (byte) stream.readUnsignedByte();
                    data = arr;
                    break;
                }

                // ---- Existing opcodes (unchanged) ----
                case 3:   data = readBytes(stream, 2); break;  // combatLevel (short)
                case 18:  data = new byte[0]; break;           // visibleOnMinimap (flag)
                case 30:  data = readBytes(stream, 2); break;  // aByte6113 (short? — examine related)
                case 95:  data = readBytes(stream, 2); break;  // combatLevel alt (short)
                case 103: data = readBytes(stream, 2); break;  // ambient/contrast (short)
                case 161: data = readBytes(stream, 2); break;  // unknown (short)
                case 98:  data = readBytes(stream, 2); break;  // resizeY
                case 99:  data = new byte[0]; break;           // renderPriority flag
                case 107: data = new byte[0]; break;           // clickable flag — WAS 2 BYTES, NOW CORRECT 0!
                case 109: data = new byte[0]; break;           // aBoolean6164 flag
                case 111: data = new byte[0]; break;           // aBoolean6165 flag
                case 113: data = readBytes(stream, 2); break;
                case 114: data = readBytes(stream, 2); break;
                case 119: data = readBytes(stream, 1); break;
                case 123: data = readBytes(stream, 2); break;
                case 125: data = readBytes(stream, 6); break;
                case 134: data = readBytes(stream, 1); break;
                case 135: data = readBytes(stream, 3); break;
                case 136: data = readBytes(stream, 3); break;
                case 137: data = readBytes(stream, 2); break;
                case 138: data = readBigSmart2Bytes(stream); break;
                case 139: data = readBigSmart2Bytes(stream); break;
                case 140: data = readBytes(stream, 1); break;
                case 141: data = new byte[0]; break;
                case 142: data = readBytes(stream, 2); break;
                case 143: data = new byte[0]; break;
                case 150: case 151: case 152: case 153: case 154:
                    data = readBytes(stream, 2); break;
                case 155: data = readBytes(stream, 4); break;
                case 158: case 159: data = new byte[0]; break;
                case 162: data = new byte[0]; break;
                case 163: data = readBytes(stream, 1); break;
                case 164: data = readBytes(stream, 4); break;
                case 165: data = readBytes(stream, 1); break;
                case 168: data = readBytes(stream, 1); break;
                default:
                    System.err.println("Unknown NPC opcode: " + opcode + " — skipping 0 bytes (may cause issues!)");
                    data = new byte[0];
            }
            rawOpcodeBytes.add(new int[]{opcode});
            rawOpcodeData.add(data);
        }

        private byte[] readBytes(InputStream stream, int count) {
            byte[] b = new byte[count];
            for (int i = 0; i < count; i++) b[i] = (byte) stream.readUnsignedByte();
            return b;
        }

        private byte[] readBigSmart2Bytes(InputStream stream) {
            int first = stream.readUnsignedByte();
            if (first >= 128) {
                byte[] b = new byte[4];
                b[0] = (byte) first;
                b[1] = (byte) stream.readUnsignedByte();
                b[2] = (byte) stream.readUnsignedByte();
                b[3] = (byte) stream.readUnsignedByte();
                return b;
            }
            return new byte[]{ (byte) first, (byte) stream.readUnsignedByte() };
        }

        public byte[] encode() {
            OutputStream out = new OutputStream();

            // Opcode 1: model IDs
            if (modelIds != null && modelIds.length > 0) {
                out.writeByte(1);
                out.writeByte(modelIds.length);
                for (int id : modelIds) writeBigSmart(out, id == -1 ? 65535 : id);
            }

            // Opcode 2: name
            if (name != null && !name.equals("null")) {
                out.writeByte(2);
                out.writeString(name);
            }

            // Opcode 12: size
            if (size != 1) {
                out.writeByte(12);
                out.writeByte(size);
            }

            // Opcode 13: idleAnimation (remapped to Matrix sequence ID)
            if (idleAnimation != -1) {
                out.writeByte(13);
                out.writeShort(idleAnimation);
            }

            // Opcode 14: walkAnimation (remapped to Matrix sequence ID)
            if (walkAnimation != -1) {
                out.writeByte(14);
                out.writeShort(walkAnimation);
            }

            // Opcode 40: colours
            if (originalColors != null && originalColors.length > 0) {
                out.writeByte(40);
                out.writeByte(originalColors.length);
                for (int i = 0; i < originalColors.length; i++) {
                    out.writeShort(originalColors[i] & 0xFFFF);
                    out.writeShort(modifiedColors[i] & 0xFFFF);
                }
            }

            // Opcodes 30–34: options
            for (int i = 0; i < 5; i++) {
                if (options[i] != null) {
                    out.writeByte(30 + i);
                    out.writeString(options[i]);
                }
            }

            // Opcode 93: not visible on map
            if (!visible) out.writeByte(93);

            // Opcode 95: combat level
            if (combatLevel != -1) {
                out.writeByte(95);
                out.writeShort(combatLevel);
            }

            // Opcode 100: light modifier
            if (lightModifier != 0) {
                out.writeByte(100);
                out.writeByte(lightModifier);
            }

            // Opcode 101: shadow modifier
            if (shadowModifier != 0) {
                out.writeByte(101);
                out.writeByte(shadowModifier / 5);
            }

            // Opcode 102: headIcon
            if (headIcon != -1) {
                out.writeByte(102);
                out.writeShort(headIcon);
            }

            // Opcode 103: rotation
            if (rotation != -1) {
                out.writeByte(103);
                out.writeShort(rotation);
            }

            // Opcode 127: render emote (animations!)
            if (renderEmote != -1) {
                out.writeByte(127);
                out.writeShort(renderEmote);
            }

            // Opcode 106/118: transforms
            if (transforms != null) {
                boolean hasExtra = transforms[transforms.length - 1] != -1;
                out.writeByte(hasExtra ? 118 : 106);
                out.writeShort(varbitId == -1 ? 65535 : varbitId);
                out.writeShort(varpId   == -1 ? 65535 : varpId);
                if (hasExtra) out.writeShort(transforms[transforms.length - 1] == -1 ? 65535 : transforms[transforms.length - 1]);
                int count = transforms.length - 2;
                out.writeByte(count);
                for (int i = 0; i <= count; i++)
                    out.writeShort(transforms[i] == -1 ? 65535 : transforms[i]);
            }

            // Opcode 249: params
            if (params != null && !params.isEmpty()) {
                out.writeByte(249);
                out.writeByte(params.size());
                for (Map.Entry<Integer, Object> entry : params.entrySet()) {
                    boolean isString = entry.getValue() instanceof String;
                    out.writeByte(isString ? 1 : 0);
                    out.writeMedium(entry.getKey());
                    if (isString) out.writeString((String) entry.getValue());
                    else          out.writeInt((Integer) entry.getValue());
                }
            }

            // Write raw (unhandled) opcodes back as-is
            for (int i = 0; i < rawOpcodeBytes.size(); i++) {
                out.writeByte(rawOpcodeBytes.get(i)[0]);
                for (byte b : rawOpcodeData.get(i)) out.writeByte(b & 0xFF);
            }

            out.writeByte(0); // terminator
            byte[] result = new byte[out.getIndex()];
            System.arraycopy(out.getBuffer(), 0, result, 0, out.getIndex());
            return result;
        }

        private void writeBigSmart(OutputStream out, int value) {
            if (value > 32767) {
                out.writeInt(value | 0x80000000);
            } else {
                out.writeShort(value >= 0 ? value : 32767);
            }
        }

        public OsrsNpcDefinition copy() {
            OsrsNpcDefinition c = new OsrsNpcDefinition();
            c.name             = this.name;
            c.modelIds         = this.modelIds         != null ? this.modelIds.clone()         : null;
            c.chatheadModelIds = this.chatheadModelIds != null ? this.chatheadModelIds.clone() : null;
            c.size             = this.size;
            c.renderEmote      = this.renderEmote;
            c.combatLevel      = this.combatLevel;
            c.headIcon         = this.headIcon;
            c.rotation         = this.rotation;
            c.visible          = this.visible;
            c.originalColors   = this.originalColors;
            c.modifiedColors   = this.modifiedColors;
            c.lightModifier    = this.lightModifier;
            c.shadowModifier   = this.shadowModifier;
            c.options          = this.options.clone();
            c.varbitId         = this.varbitId;
            c.varpId           = this.varpId;
            c.transforms       = this.transforms != null ? this.transforms.clone() : null;
            c.params           = this.params;
            c.idleAnimation    = this.idleAnimation;
            c.walkAnimation    = this.walkAnimation;
            c.rawOpcodeBytes.addAll(this.rawOpcodeBytes);
            c.rawOpcodeData.addAll(this.rawOpcodeData);
            return c;
        }
    }

    // -------------------------------------------------------------------------
    // OsrsRenderAnim — Index 2, Archive 32
    // -------------------------------------------------------------------------
    static class OsrsRenderAnim {
        public int   walkAnim    = -1;
        public int   runAnim     = -1;
        public int   standAnim   = -1;
        public int   rotate180   = -1;
        public int   rotateLeft  = -1;
        public int   rotateRight = -1;
        public int   standTurn   = -1;
        public int[] extraAnims;

        private final java.util.List<int[]>  rawOpcodes = new java.util.ArrayList<>();
        private final java.util.List<byte[]> rawData    = new java.util.ArrayList<>();

        public void decode(InputStream stream) {
            for (;;) {
                int opcode = stream.readUnsignedByte();
                if (opcode == 0) break;
                if (opcode == 1) {
                    standAnim = stream.readUnsignedShort();
                    walkAnim  = stream.readUnsignedShort();
                    if (standAnim == 65535) standAnim = -1;
                    if (walkAnim  == 65535) walkAnim  = -1;
                } else if (opcode == 2) {
                    runAnim = stream.readUnsignedShort();
                    if (runAnim == 65535) runAnim = -1;
                } else if (opcode == 3) {
                    rotate180 = stream.readUnsignedShort();
                    if (rotate180 == 65535) rotate180 = -1;
                } else if (opcode == 4) {
                    rotateLeft = stream.readUnsignedShort();
                    if (rotateLeft == 65535) rotateLeft = -1;
                } else if (opcode == 5) {
                    rotateRight = stream.readUnsignedShort();
                    if (rotateRight == 65535) rotateRight = -1;
                } else if (opcode == 6) {
                    standTurn = stream.readUnsignedShort();
                    if (standTurn == 65535) standTurn = -1;
                } else if (opcode == 52) {
                    int count = stream.readUnsignedByte();
                    extraAnims = new int[count];
                    for (int i = 0; i < count; i++) {
                        extraAnims[i] = stream.readUnsignedShort();
                        if (extraAnims[i] == 65535) extraAnims[i] = -1;
                    }
                } else {
                    rawOpcodes.add(new int[]{opcode});
                    rawData.add(new byte[]{ (byte) stream.readUnsignedByte(), (byte) stream.readUnsignedByte() });
                }
            }
        }

        public byte[] encode() {
            OutputStream out = new OutputStream();
            if (standAnim != -1 || walkAnim != -1) {
                out.writeByte(1);
                out.writeShort(standAnim == -1 ? 65535 : standAnim);
                out.writeShort(walkAnim  == -1 ? 65535 : walkAnim);
            }
            if (runAnim     != -1) { out.writeByte(2); out.writeShort(runAnim);     }
            if (rotate180   != -1) { out.writeByte(3); out.writeShort(rotate180);   }
            if (rotateLeft  != -1) { out.writeByte(4); out.writeShort(rotateLeft);  }
            if (rotateRight != -1) { out.writeByte(5); out.writeShort(rotateRight); }
            if (standTurn   != -1) { out.writeByte(6); out.writeShort(standTurn);   }
            if (extraAnims  != null) {
                out.writeByte(52);
                out.writeByte(extraAnims.length);
                for (int a : extraAnims) out.writeShort(a == -1 ? 65535 : a);
            }
            for (int i = 0; i < rawOpcodes.size(); i++) {
                out.writeByte(rawOpcodes.get(i)[0]);
                for (byte b : rawData.get(i)) out.writeByte(b & 0xFF);
            }
            out.writeByte(0);
            byte[] result = new byte[out.getIndex()];
            System.arraycopy(out.getBuffer(), 0, result, 0, out.getIndex());
            return result;
        }

        public OsrsRenderAnim copy() {
            OsrsRenderAnim c = new OsrsRenderAnim();
            c.walkAnim    = this.walkAnim;
            c.runAnim     = this.runAnim;
            c.standAnim   = this.standAnim;
            c.rotate180   = this.rotate180;
            c.rotateLeft  = this.rotateLeft;
            c.rotateRight = this.rotateRight;
            c.standTurn   = this.standTurn;
            c.extraAnims  = this.extraAnims != null ? this.extraAnims.clone() : null;
            c.rawOpcodes.addAll(this.rawOpcodes);
            c.rawData.addAll(this.rawData);
            return c;
        }
    }

    // -------------------------------------------------------------------------
    // OsrsSequence — Index 20
    // -------------------------------------------------------------------------
    static class OsrsSequence {
        public int[] frameIds;
        public int[] frameLengths;

        private final java.util.List<int[]>  rawOpcodes = new java.util.ArrayList<>();
        private final java.util.List<byte[]> rawData    = new java.util.ArrayList<>();

        public void decode(InputStream stream) {
            for (;;) {
                int opcode = stream.readUnsignedByte();
                if (opcode == 0) break;
                if (opcode == 1) {
                    int count = stream.readUnsignedShort();
                    frameLengths = new int[count];
                    frameIds     = new int[count];
                    for (int i = 0; i < count; i++)
                        frameLengths[i] = stream.readUnsignedShort();
                    for (int i = 0; i < count; i++)
                        frameIds[i] = stream.readUnsignedShort();
                    for (int i = 0; i < count; i++)
                        frameIds[i] = (stream.readUnsignedShort() << 16) | frameIds[i];
                } else if (opcode == 2) {
                    storeRaw(stream, opcode, 2);
                } else if (opcode == 3) {
                    int count = stream.readUnsignedByte();
                    byte[] arr = new byte[1 + count];
                    arr[0] = (byte) count;
                    for (int i = 0; i < count; i++) arr[i+1] = (byte) stream.readUnsignedByte();
                    rawOpcodes.add(new int[]{opcode}); rawData.add(arr);
                } else if (opcode == 4) {
                    rawOpcodes.add(new int[]{opcode}); rawData.add(new byte[0]);
                } else if (opcode == 5 || opcode == 8 || opcode == 9 || opcode == 10 || opcode == 11) {
                    storeRaw(stream, opcode, 1);
                } else if (opcode == 6 || opcode == 7) {
                    storeRaw(stream, opcode, 2);
                } else if (opcode == 12) {
                    int count = stream.readUnsignedByte();
                    byte[] arr = new byte[1 + count * 4];
                    arr[0] = (byte) count;
                    for (int i = 0; i < count; i++) {
                        int low = stream.readUnsignedShort();
                        arr[1 + i*2]   = (byte)(low >> 8);
                        arr[1 + i*2+1] = (byte)(low & 0xFF);
                    }
                    for (int i = 0; i < count; i++) {
                        int high = stream.readUnsignedShort();
                        arr[1 + count*2 + i*2]   = (byte)(high >> 8);
                        arr[1 + count*2 + i*2+1] = (byte)(high & 0xFF);
                    }
                    rawOpcodes.add(new int[]{opcode}); rawData.add(arr);
                } else if (opcode == 13) {
                    // handledSounds — complex, skip carefully
                    int count = stream.readUnsignedShort();
                    java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                    buf.write(count >> 8); buf.write(count & 0xFF);
                    for (int i = 0; i < count; i++) {
                        int n = stream.readUnsignedByte();
                        buf.write(n);
                        if (n > 0) {
                            buf.write(stream.readUnsignedByte());
                            buf.write(stream.readUnsignedByte());
                            buf.write(stream.readUnsignedByte());
                            for (int j = 1; j < n; j++) {
                                buf.write(stream.readUnsignedByte());
                                buf.write(stream.readUnsignedByte());
                            }
                        }
                    }
                    rawOpcodes.add(new int[]{opcode}); rawData.add(buf.toByteArray());
                } else if (opcode == 14 || opcode == 15 || opcode == 16) {
                    rawOpcodes.add(new int[]{opcode}); rawData.add(new byte[0]);
                } else {
                    System.err.println("Unknown sequence opcode: " + opcode);
                    rawOpcodes.add(new int[]{opcode}); rawData.add(new byte[0]);
                }
            }
        }

        private void storeRaw(InputStream stream, int opcode, int bytes) {
            byte[] arr = new byte[bytes];
            for (int i = 0; i < bytes; i++) arr[i] = (byte) stream.readUnsignedByte();
            rawOpcodes.add(new int[]{opcode});
            rawData.add(arr);
        }

        public byte[] encode() {
            OutputStream out = new OutputStream();
            if (frameIds != null) {
                out.writeByte(1);
                out.writeShort(frameIds.length);
                for (int len : frameLengths) out.writeShort(len);
                for (int id  : frameIds)    out.writeShort(id & 0xFFFF);
                for (int id  : frameIds)    out.writeShort((id >> 16) & 0xFFFF);
            }
            for (int i = 0; i < rawOpcodes.size(); i++) {
                out.writeByte(rawOpcodes.get(i)[0]);
                for (byte b : rawData.get(i)) out.writeByte(b & 0xFF);
            }
            out.writeByte(0);
            byte[] result = new byte[out.getIndex()];
            System.arraycopy(out.getBuffer(), 0, result, 0, out.getIndex());
            return result;
        }

        public OsrsSequence copy() {
            OsrsSequence c = new OsrsSequence();
            c.frameIds     = this.frameIds     != null ? this.frameIds.clone()     : null;
            c.frameLengths = this.frameLengths != null ? this.frameLengths.clone() : null;
            c.rawOpcodes.addAll(this.rawOpcodes);
            c.rawData.addAll(this.rawData);
            return c;
        }
    }
}
