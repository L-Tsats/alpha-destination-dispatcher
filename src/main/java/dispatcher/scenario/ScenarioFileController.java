package dispatcher.scenario;

import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JTextField;
import javax.swing.filechooser.FileNameExtensionFilter;

import dispatcher.building.Building;
import dispatcher.sim.traffic.Knot;
import dispatcher.sim.traffic.TrafficType;
public class ScenarioFileController {
    private final JFrame parent;
    private final LambdaCurvePanel graphPanel;
    private final KnotController knotController;
    private final JComboBox<Building> buildingBox;
    private final JComboBox<TrafficType> trafficBox;
    private final JTextField lengthField;
    private final JTextField seedField;
    private File lastDirectory = getInitialDirectory();

    public ScenarioFileController(JFrame parent, LambdaCurvePanel graphPanel,
                                  KnotController knotController,
                                  JComboBox<Building> buildingBox,
                                  JComboBox<TrafficType> trafficBox,
                                  JTextField lengthField, JTextField seedField) {                            
        this.parent = parent;
        this.graphPanel = graphPanel;
        this.knotController = knotController;
        this.buildingBox = buildingBox;
        this.trafficBox = trafficBox;
        this.lengthField = lengthField;
        this.seedField = seedField;

        //"lits" dirty when building seed or traffic changes
        buildingBox.addActionListener(e -> graphPanel.setDirty(true));
        trafficBox.addActionListener(e -> graphPanel.setDirty(true));
        seedField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                graphPanel.setDirty(true);
            }
        });
    }

    private static File getInitialDirectory() {
        File projectDir = new File(System.getProperty("user.dir"));
        File scenariosDir = new File(projectDir, "scenarios");
        return scenariosDir.isDirectory() ? scenariosDir : projectDir;
    }

    private JFileChooser createChooser(String title) {
        JFileChooser chooser = new JFileChooser(lastDirectory);
        chooser.setDialogTitle(title);
        chooser.setFileFilter(new FileNameExtensionFilter("JSON Scenario Files (*.json)", "json"));
        return chooser;
    }
    private boolean confirmDiscardChanges(String title, String message) {
        if (!graphPanel.isDirty()) {
            return true;
        }
        int choice = JOptionPane.showConfirmDialog(
            parent, message, title, JOptionPane.YES_NO_OPTION
        );
        return choice == JOptionPane.YES_OPTION;
    }

    public void handleExit() {
        if (!confirmDiscardChanges("Exit", "You have unsaved changes. Exit without saving?")) {
            return;
        }
        parent.dispose();
        System.exit(0);
    }

    public void handleCreate() {
        if (!confirmDiscardChanges("New Scenario", "You have unsaved changes. Create a new scenario anyway?")) {
            return;
        }
        
        buildingBox.setSelectedIndex(0);
        trafficBox.setSelectedIndex(0);
        lengthField.setText("5");
        seedField.setText("1");

        List<Knot> knots = graphPanel.getKnots();
        knots.clear();
        knots.add(new Knot(0, 2));
        graphPanel.setLengthMinutes(5);
        knotController.handleClear();
        graphPanel.setDirty(false);
    }

    public void handleSave() {
        int length;
        int seed;
        try {
            length = Integer.parseInt(lengthField.getText().trim());
            seed = Integer.parseInt(seedField.getText().trim());
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(parent, "Length and Seed must be valid whole numbers.");
            return;
        }
        
        if (length <= 0) {
            JOptionPane.showMessageDialog(parent, "Length must be greater than 0.");
            return;
        }
        List<Knot> knots = graphPanel.getKnots();
        for (Knot k : knots) {
            if (k.getStartMinute() >= length) {
                JOptionPane.showMessageDialog(parent,
                    "Cannot save: a knot exists at t = " + k.getStartMinute()
                    + ", which is outside Length (" + length + ").");
                return;
            }
            if (k.getLambda() <= 0) {
                JOptionPane.showMessageDialog(parent,
                    "Cannot save: every knot must have λ greater than 0.");
                return;
            }
        }
        graphPanel.setLengthMinutes(length);
        JFileChooser chooser = createChooser("Save Scenario");
    
        if (chooser.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        File file = chooser.getSelectedFile();
        lastDirectory = file.getParentFile();
        if (!file.getName().toLowerCase().endsWith(".json")) {
            file = new File(file.getParentFile(), file.getName() + ".json");
        }

        if (file.exists()) {
            int overwrite = JOptionPane.showConfirmDialog(
                parent, file.getName() + " already exists. Overwrite it?",
                "Confirm Overwrite", JOptionPane.YES_NO_OPTION
            );
            if (overwrite != JOptionPane.YES_OPTION) {
                return;
            }
        }

        String fileName = file.getName();
        String scenarioName = fileName.substring(0, fileName.length() - 5);

        Building building = (Building) buildingBox.getSelectedItem();
        TrafficType traffic = (TrafficType) trafficBox.getSelectedItem();

        try {
            ScenarioFile sf = ScenarioFile.generate(scenarioName, building, length, traffic, knots, seed);
            sf.save(file.toPath());
            graphPanel.setDirty(false);
            JOptionPane.showMessageDialog(parent, "Scenario saved to:\n" + file.getAbsolutePath());
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(parent, "Invalid scenario: " + ex.getMessage());
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(parent, "Error saving file: " + ex.getMessage());
        }
    }

    public void handleOpen() {
        if (!confirmDiscardChanges("Open Scenario", "You have unsaved changes. Open another file anyway?")) {
            return;
        }

        JFileChooser chooser = createChooser("Open Scenario");

        if (chooser.showOpenDialog(parent) != JFileChooser.APPROVE_OPTION) {
            return;
        }

        File file = chooser.getSelectedFile();
        lastDirectory = file.getParentFile();
        try {
            ScenarioFile sf = ScenarioFile.load(file.toPath());
            ScenarioFile.Recipe recipe = sf.recipe();

            if (recipe == null || recipe.knots() == null || recipe.knots().isEmpty()) {
                JOptionPane.showMessageDialog(parent,
                "This scenario file does not contain a λ(t) curve recipe (e.g. a hand-crafted demo file) and cannot be edited here.");
                return;
            }
            buildingBox.setSelectedItem(sf.building());
            trafficBox.setSelectedItem(TrafficType.valueOf(recipe.traffic()));
            lengthField.setText(String.valueOf(sf.lengthMinutes()));
            seedField.setText(String.valueOf(recipe.seed()));
            List<Knot> knots = graphPanel.getKnots();
            knots.clear();
            for (ScenarioFile.KnotEntry ke : recipe.knots()) {
                knots.add(new Knot(ke.minute(), ke.lambda()));
            }
            knots.sort(Comparator.comparingDouble(Knot::getStartMinute));

            graphPanel.setLengthMinutes(sf.lengthMinutes());
            knotController.handleClear();
            graphPanel.setDirty(false);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(parent, "Error reading file: " + e.getMessage());
        } catch (RuntimeException e) {
            JOptionPane.showMessageDialog(parent, "Could not load scenario file: " + e.getMessage());
        }
    }
}
