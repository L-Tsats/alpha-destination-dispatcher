package dispatcher.scenario;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.ToolTipManager;

import dispatcher.sim.traffic.Knot;

public class LambdaCurvePanel extends JPanel{
    private static final int PAD = 50;
    private static final int R = 6;

    private List<Knot> knots = new ArrayList<>();
    private int lengthMinutes = 5;
    private int selectedIndex = -1;
    private final JTextField lambdaField;   
    private final JTextField tField;
    private boolean dirty = false;

    public LambdaCurvePanel(JTextField lambdaField,JTextField tField){
        this.lambdaField = lambdaField;
        this.tField = tField;

        this.setBackground(Color.white);
        this.setBorder(BorderFactory.createLineBorder(Color.lightGray));
        this.setFocusable(true);
        ToolTipManager.sharedInstance();
        ToolTipManager.sharedInstance().setInitialDelay(100);
        knots.add(new Knot(0, 2));

        this.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                requestFocusInWindow();
                selectedIndex = findKnotAt(e.getX(), e.getY());
                if (selectedIndex != -1) {
                    Knot k = knots.get(selectedIndex);
                    lambdaField.setText(String.valueOf(k.getLambda()));
                    tField.setText(String.valueOf(k.getStartMinute()));
                    tField.setEnabled(k.getStartMinute() != 0);
                } else {
                    tField.setEnabled(true);
                }
                repaint();
            }
        });

        this.addMouseMotionListener(new MouseMotionAdapter(){
            @Override
            public void mouseMoved(MouseEvent e) {
                int hit = findKnotAt(e.getX(),e.getY());
                if (hit != -1) {
                    Knot k = knots.get(hit);
                    setToolTipText("t = " + k.getStartMinute() + ", λ = " + k.getLambda());
                } else {
                    setToolTipText(null);
                }
            }
        });
    }

    private int findKnotAt(int mx, int my) {
        double maxLambda = getMaxLambda();
        for (int i = 0; i <knots.size(); i++) {
            Knot k = knots.get(i);
            int kx = tToX(k.getStartMinute());
            int ky = lambdaToY(k.getLambda(), maxLambda);
            if (Math.hypot(mx - kx, my - ky) <= 10) {
                return i;
            }
        }
        return -1;
    }

    private double getMaxLambda() {
        double max = 0;
        for (Knot k : knots) {
            if (k.getLambda() > max){
                max = k.getLambda();
            }
        }
        return Math.max(10.0, Math.ceil(max * 1.2));
    }
    private int tToX(double t) {
        int graphWidth = getWidth() - 2 * PAD - 10;
        return (int) (PAD + 10 + (t / lengthMinutes) * graphWidth);
    }

    private int lambdaToY(double lambda, double maxLambda) {
        int graphHeight = getHeight() - 2 * PAD;
        return (int) ((getHeight() - PAD) - (lambda / maxLambda) * graphHeight);
    }
    @Override
    protected  void paintComponent(Graphics g) {
        super.paintComponent(g);

        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int w = getWidth();
        int h = getHeight();
        double maxLambda = getMaxLambda();
        g2.setColor(Color.darkGray);
        g2.setStroke(new BasicStroke(1.5f));
        g2.drawLine(PAD, h-PAD, w-PAD, h-PAD);
        g2.drawLine(PAD, h-PAD, PAD, PAD);
        g2.drawString("0", PAD - 15, h - PAD +15);
        g2.drawString("t (min)", w - PAD - 35, h - PAD + 30);
        g2.drawString(String.valueOf(lengthMinutes), w - PAD - 5, h - PAD +15);
        g2.drawString("λ", PAD - 15, PAD - 10);
        g2.drawString(String.valueOf((int)maxLambda),PAD -35 ,PAD +5 );
        if (knots.isEmpty()) {
            return ;
        }

        g2.setColor(Color.blue);
        g2.setStroke(new BasicStroke(2f));
        for (int i = 0; i < knots.size()-1; i++) {
            Knot k1 = knots.get(i);
            Knot k2 = knots.get(i + 1);
            g2.drawLine(tToX(k1.getStartMinute()), lambdaToY(k1.getLambda(), maxLambda),
            tToX(k2.getStartMinute()), lambdaToY(k2.getLambda(), maxLambda));
        }
        Knot last = knots.get(knots.size()-1);
        int lastY = lambdaToY(last.getLambda(), maxLambda);
        g2.drawLine(tToX(last.getStartMinute()), lastY, tToX(lengthMinutes), lastY);

        for (int i = 0; i < knots.size(); i++) {
            Knot k = knots.get(i);
            int kx = tToX(k.getStartMinute());
            int ky = lambdaToY(k.getLambda(), maxLambda);

            if (i == selectedIndex) {
                g2.setColor(Color.BLACK);
                g2.fillOval(kx - R, ky - R, 2 * R, 2 * R);
                g2.drawString("(t=" + k.getStartMinute() + ", λ=" + k.getLambda() + ")", kx + 10, ky - 8);
            } else {
                g2.setColor(Color.WHITE);
                g2.fillOval(kx - R, ky - R, 2 * R, 2 * R);
                g2.setColor(new Color(30, 100, 200));
                g2.drawOval(kx - R, ky - R, 2 * R, 2 * R);
            }
        }
    }
    public List<Knot> getKnots() { return knots; }
    public int getSelectedIndex() { return selectedIndex; }
    public void setSelectedIndex(int index) { this.selectedIndex = index; }
    public int getLengthMinutes() { return lengthMinutes; }
    public void setLengthMinutes(int lengthMinutes) {
        this.lengthMinutes = lengthMinutes;
        repaint();
    }
    public boolean isDirty() { return dirty; }
    public void setDirty(boolean dirty) { this.dirty = dirty; }
}
