package chesscoach;

import com.formdev.flatlaf.FlatDarkLaf;

import javax.swing.*;
import java.io.File;
import java.io.IOException;

public final class Main {
    private static final long SMALL_HEAP = 420L * 1024 * 1024;

    public static void main(String[] args) {
        if (relaunchWithSmallHeap()) return;

        FlatDarkLaf.setup();
        UIManager.put("Button.arc", 10);
        UIManager.put("Component.arc", 10);
        UIManager.put("TextComponent.arc", 10);

        SwingUtilities.invokeLater(() -> {
            Config cfg = Config.load();
            if (cfg == null) {
                Config blank = new Config();
                cfg = SetupDialog.show(null, blank);
                if (cfg == null) {
                    System.exit(0);
                    return;
                }
                try {
                    cfg.save();
                } catch (IOException e) {
                    JOptionPane.showMessageDialog(null, "Could not save config.properties: " + e.getMessage(),
                            "Chess Coach", JOptionPane.WARNING_MESSAGE);
                }
            }
            new MainFrame(cfg).setVisible(true);
        });
    }

    /**
     * Double-clicking the JAR starts a JVM with a default (large) heap. On a 4 GB machine we relaunch once with a
     * small heap and the serial GC so app + engine stay well under budget. The jpackage EXE already passes -Xmx384m,
     * so this is skipped there.
     */
    private static boolean relaunchWithSmallHeap() {
        try {
            if (System.getProperty("chesscoach.child") != null) return false;
            if (Runtime.getRuntime().maxMemory() <= SMALL_HEAP) return false;
            File jar = new File(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (!jar.isFile() || !jar.getName().toLowerCase().endsWith(".jar")) return false;
            String java = ProcessHandle.current().info().command().orElse(null);
            if (java == null) return false;
            ProcessBuilder pb = new ProcessBuilder(java, "-Xmx384m", "-XX:+UseSerialGC", "-XX:MaxHeapFreeRatio=30",
                    "-XX:MinHeapFreeRatio=10", "-Dchesscoach.child=1", "-jar", jar.getAbsolutePath());
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            pb.start();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
