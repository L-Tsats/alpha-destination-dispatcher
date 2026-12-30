package dispatcher.scenario;
import java.util.Comparator;
import java.util.List;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JTextField;

import dispatcher.sim.traffic.Knot;

public class KnotController {
    private final JFrame parent;
    private final LambdaCurvePanel graphPanel;
    private final JTextField lambdaField;
    private final JTextField tField;
    private final JTextField lengthField;

    public KnotController(JFrame parent, LambdaCurvePanel graphPanel,
                          JTextField lambdaField, JTextField tField, JTextField lengthField) {
        this.parent = parent;
        this.graphPanel = graphPanel;
        this.lambdaField = lambdaField;
        this.tField = tField;
        this.lengthField = lengthField;
    }

    public void handleClear() {
        lambdaField.setText("");
        tField.setText("");
        tField.setEnabled(true);
        graphPanel.setSelectedIndex(-1);
        graphPanel.repaint();

    }

    public void handleLengthChange() {
        try {
            int newlength = Integer.parseInt(lengthField.getText().trim());
            if (newlength == graphPanel.getLengthMinutes()) { return; }
            if (newlength <= 0) {
                JOptionPane.showMessageDialog(parent, "Length must be greater than 0.");
                lengthField.setText(String.valueOf(graphPanel.getLengthMinutes()));
                return;
            }

            for (Knot k: graphPanel.getKnots()) {
                if (k.getStartMinute() >= newlength) {
                    JOptionPane.showMessageDialog(parent,
                    "Cannot set length to " + newlength + " because a knot exists at t = " + k.getStartMinute());
                    lengthField.setText(String.valueOf(graphPanel.getLengthMinutes()));
                    return;
                }
            }
            graphPanel.setLengthMinutes(newlength);
            graphPanel.setDirty(true);
        } catch (NumberFormatException e){
            JOptionPane.showMessageDialog(parent, "Please enter a valid whole number for Length.");
            lengthField.setText(String.valueOf(graphPanel.getLengthMinutes()));
        }
    }

    public void handleAdd() {
        try {
            double lambda = Double.parseDouble(lambdaField.getText().trim());
            double t = Double.parseDouble(tField.getText().trim());
            //check if lambda is negative
            if (lambda <= 0) {
                JOptionPane.showMessageDialog(parent, "λ must be greater than 0");
                return ;
            }
            //check if t is neagtive or bigger than the length
            if (t < 0 || t >= graphPanel.getLengthMinutes()) {
                JOptionPane.showMessageDialog(parent, "t must be between 0 and " + graphPanel.getLengthMinutes() + ".");
                return ;
            }
            List <Knot> knots = graphPanel.getKnots(); 
            for (Knot k : knots) {
                if (k.getStartMinute() == t) {
                    JOptionPane.showMessageDialog(parent, "this knot at t=" + t + " already exists");
                    return ;
                }
            }
            knots.add(new Knot(t, lambda));
            knots.sort(Comparator.comparingDouble(Knot::getStartMinute));
            graphPanel.setDirty(true);
            handleClear();
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(parent, "enter valid numbers for t and λ");
        }
    }

    public void handleDelete() {
        int idx = graphPanel.getSelectedIndex();
        if (idx == -1) {
            JOptionPane.showMessageDialog(parent, "first click on a knot");
            return ;
        }

        List <Knot> knots = graphPanel.getKnots();
        if (knots.get(idx).getStartMinute() == 0) {
            JOptionPane.showMessageDialog(parent, "You cannot delete the starting knot at t = 0.");
            return;
        }
        
        knots.remove(idx);
        graphPanel.setDirty(true);
        handleClear();
    }

    public void handleChange() {
        int idx = graphPanel.getSelectedIndex();
        if (idx == -1) {
            JOptionPane.showMessageDialog(parent, "first click on a knot");
            return ;
        }
        try{
            double lambda = Double.parseDouble(lambdaField.getText().trim());
            double t = Double.parseDouble(tField.getText().trim());

            if (lambda <= 0) {
                JOptionPane.showMessageDialog(parent, "λ must be greater than 0");
                return ;
            }
            
            List <Knot> knots = graphPanel.getKnots();
            
            if (knots.get(idx).getStartMinute() == 0 && t != 0) {
                JOptionPane.showMessageDialog(parent, "The starting knot must stay at t = 0 (you can only change its λ).");
                return;
            }

            if (t < 0 || t >= graphPanel.getLengthMinutes()) {
                JOptionPane.showMessageDialog(parent, "t must be between 0 and " + graphPanel.getLengthMinutes() + ".");
                return ;
            }
            
            for (int i = 0; i < knots.size(); i++) {
                if (i != idx && knots.get(i).getStartMinute() == t) {
                    JOptionPane.showMessageDialog(parent, "Another knot already exists at t = " + t + ".");
                    return;
                }
            }
            knots.set(idx, new Knot(t, lambda));
            knots.sort(Comparator.comparingDouble(Knot::getStartMinute));
            graphPanel.setDirty(true);
            handleClear();
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(parent, "Please enter valid numbers for λ and t.");
        }

    }
}
