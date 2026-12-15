package chesscoach;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.File;

/** First-launch / settings dialog: stockfish.exe, Gemini API key, model. */
final class SetupDialog extends JDialog {
    private final JTextField sfField = new JTextField(30);
    private final JPasswordField keyField = new JPasswordField(30);
    private final JComboBox<String> modelBox = new JComboBox<>(Config.MODELS);
    private final JPasswordField lichessField = new JPasswordField(30);
    private final Config initial;
    private Config result;

    private SetupDialog(Frame owner, Config initial) {
        super(owner, "Chess Coach - Setup", true);
        this.initial = initial;
        lichessField.setText(initial.lichessToken == null ? "" : initial.lichessToken);
        sfField.setText(initial.stockfishPath);
        keyField.setText(initial.apiKey);
        modelBox.setEditable(true);
        modelBox.setSelectedItem(initial.model == null || initial.model.isBlank() ? Config.MODELS[0] : initial.model);

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(16, 16, 8, 16));
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(5, 4, 5, 4);
        g.anchor = GridBagConstraints.WEST;

        g.gridx = 0; g.gridy = 0; g.gridwidth = 3;
        JLabel title = new JLabel("Welcome to Chess Coach");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 18f));
        form.add(title, g);

        g.gridy = 1;
        form.add(new JLabel("<html>Pick your Stockfish engine and (optionally) add a Gemini API key.<br>"
                + "Get a free key at aistudio.google.com/apikey.</html>"), g);

        g.gridwidth = 1; g.gridy = 2; g.gridx = 0;
        form.add(new JLabel("Stockfish (stockfish.exe)"), g);
        g.gridx = 1; g.fill = GridBagConstraints.HORIZONTAL; g.weightx = 1;
        form.add(sfField, g);
        g.gridx = 2; g.fill = GridBagConstraints.NONE; g.weightx = 0;
        JButton browse = new JButton("Browse...");
        browse.addActionListener(e -> browse());
        form.add(browse, g);

        g.gridy = 3; g.gridx = 0;
        form.add(new JLabel("Gemini API key"), g);
        g.gridx = 1; g.fill = GridBagConstraints.HORIZONTAL; g.weightx = 1;
        form.add(keyField, g);
        g.gridx = 2; g.fill = GridBagConstraints.NONE; g.weightx = 0;
        JCheckBox show = new JCheckBox("Show");
        char echo = keyField.getEchoChar();
        show.addActionListener(e -> keyField.setEchoChar(show.isSelected() ? (char) 0 : echo));
        form.add(show, g);

        g.gridy = 4; g.gridx = 0;
        form.add(new JLabel("Gemini model"), g);
        g.gridx = 1; g.fill = GridBagConstraints.HORIZONTAL; g.weightx = 1;
        form.add(modelBox, g);

        g.gridy = 5; g.gridx = 0; g.fill = GridBagConstraints.NONE; g.weightx = 0;
        form.add(new JLabel("Lichess token (opening explorer)"), g);
        g.gridx = 1; g.fill = GridBagConstraints.HORIZONTAL; g.weightx = 1;
        form.add(lichessField, g);
        g.gridx = 2; g.fill = GridBagConstraints.NONE; g.weightx = 0;
        JCheckBox showLi = new JCheckBox("Show");
        char echoLi = lichessField.getEchoChar();
        showLi.addActionListener(e -> lichessField.setEchoChar(showLi.isSelected() ? (char) 0 : echoLi));
        form.add(showLi, g);

        g.gridy = 6; g.gridx = 0; g.gridwidth = 3; g.fill = GridBagConstraints.NONE;
        form.add(new JLabel("<html>Optional. Lichess now requires a free personal access token (no scopes needed) for the opening<br>"
                + "explorer: lichess.org/account/oauth/token. Without it, opening names/statistics stay off.</html>"), g);
        g.gridwidth = 1;

        JButton ok = new JButton("Save and Start");
        JButton cancel = new JButton("Cancel");
        ok.addActionListener(e -> onOk());
        cancel.addActionListener(e -> dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        buttons.add(cancel);
        buttons.add(ok);

        getRootPane().setDefaultButton(ok);
        setLayout(new BorderLayout());
        add(form, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);
        pack();
        setResizable(false);
        setLocationRelativeTo(owner);
    }

    private void browse() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Select stockfish.exe");
        fc.setFileFilter(new FileNameExtensionFilter("Executables (*.exe)", "exe"));
        File cur = new File(sfField.getText().trim());
        if (cur.getParentFile() != null && cur.getParentFile().isDirectory()) fc.setCurrentDirectory(cur.getParentFile());
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) sfField.setText(fc.getSelectedFile().getAbsolutePath());
    }

    private void onOk() {
        String sf = sfField.getText().trim();
        if (!new File(sf).isFile()) {
            JOptionPane.showMessageDialog(this, "Please select a valid Stockfish executable.", "Stockfish not found", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String key = new String(keyField.getPassword()).trim();
        if (key.isEmpty()) {
            int a = JOptionPane.showConfirmDialog(this, "No API key entered. The AI coach will be disabled (the engine, badges and board still work).\nContinue?",
                    "No Gemini key", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (a != JOptionPane.OK_OPTION) return;
        }
        Config c = new Config();
        c.stockfishPath = sf;
        c.apiKey = key;
        c.lichessToken = new String(lichessField.getPassword()).trim();
        c.chessComUser = initial.chessComUser;      // saved from the Puzzles tab, keep it
        c.puzzleRating = initial.puzzleRating;
        Object m = modelBox.getSelectedItem();
        c.model = m == null || m.toString().isBlank() ? Config.MODELS[0] : m.toString().trim();
        result = c;
        dispose();
    }

    /** Returns the new config, or null if cancelled. */
    static Config show(Frame owner, Config initial) {
        Config saved = Config.load();   // auto-load whatever was saved last time
        SetupDialog d = new SetupDialog(owner, saved != null ? saved : initial);
        d.setVisible(true);
        return d.result;
    }
}
