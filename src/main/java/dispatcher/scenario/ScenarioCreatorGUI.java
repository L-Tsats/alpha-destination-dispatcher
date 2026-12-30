package dispatcher.scenario;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.border.TitledBorder;
import javax.swing.UIManager;

import dispatcher.building.Building;
import dispatcher.sim.traffic.TrafficType;

public class ScenarioCreatorGUI extends JFrame{
    private final JButton createbtn = new JButton("Create");
    private final JButton savebtn = new JButton("Save");
    private final JButton openbtn = new JButton("Open");

    private final JComboBox<Building> buildingbox = new JComboBox<>(Building.values());
    private final JComboBox<TrafficType> trafficbox = new JComboBox<>(TrafficType.values());
    private final JTextField lengthfield = new JTextField("5",4);
    private final JTextField seedfield = new JTextField("1",5);
    private final JTextField lambdafield = new JTextField(6);
    private final JTextField tfield = new JTextField(6);

    private final JButton addbtn = new JButton("Add");
    private final JButton deletebtn = new JButton("Delete");
    private final JButton changebtn = new JButton("Change");
    private final JButton clearbtn = new JButton("Clear");
    private final LambdaCurvePanel graphPanel;

    public ScenarioCreatorGUI() {
        this.setTitle("Scenario creator");
        this.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        this.setSize(1000, 600);
        this.setLayout(new BorderLayout(10,10));

        //code for the top panel of the frame
        JPanel topPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        topPanel.add(createbtn);
        topPanel.add(openbtn);
        topPanel.add(savebtn);
        topPanel.add(new JLabel("Building :"));
        topPanel.add(buildingbox);
        topPanel.add(new JLabel("Traffic :"));
        topPanel.add(trafficbox);
        topPanel.add(new JLabel("Length (min) :"));
        topPanel.add(lengthfield);
        topPanel.add(new JLabel("Seed :"));
        topPanel.add(seedfield);
        this.add(topPanel,BorderLayout.NORTH);

        //code for the panel of the knots control
        JPanel controlsPanel = new JPanel(new GridLayout(4,2,5,5));
        controlsPanel.setBorder(BorderFactory.createTitledBorder(BorderFactory.createLineBorder(Color.GRAY,2),"KNOTS",TitledBorder.LEFT,TitledBorder.BELOW_TOP));
        controlsPanel.add(new JLabel("λ :",SwingConstants.RIGHT));
        controlsPanel.add(lambdafield);
        controlsPanel.add(new JLabel("t :",SwingConstants.RIGHT));
        controlsPanel.add(tfield);
        controlsPanel.add(addbtn);
        controlsPanel.add(deletebtn);
        controlsPanel.add(changebtn);
        controlsPanel.add(clearbtn);
        JPanel rightcontroller = new JPanel();
        rightcontroller.add(controlsPanel);
        this.add(rightcontroller,BorderLayout.EAST);

        this.graphPanel = new LambdaCurvePanel(lambdafield, tfield);
        this.add(graphPanel, BorderLayout.CENTER);

        addbtn.setFocusable(false);
        deletebtn.setFocusable(false);
        changebtn.setFocusable(false);
        createbtn.setFocusable(false);
        openbtn.setFocusable(false);
        savebtn.setFocusable(false);
        clearbtn.setFocusable(false);

        //links the buttons to their methods 
        KnotController controller = new KnotController(this, graphPanel, lambdafield, tfield, lengthfield);
        addbtn.addActionListener(e -> controller.handleAdd());
        deletebtn.addActionListener(e -> controller.handleDelete());
        changebtn.addActionListener(e -> controller.handleChange());
        clearbtn.addActionListener(e -> controller.handleClear());
        lengthfield.addActionListener(e -> controller.handleLengthChange());

        lengthfield.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                controller.handleLengthChange();
            }
        });

        //links the up-left buttons to their methods 
        ScenarioFileController fileController = new ScenarioFileController(
            this, graphPanel, controller, buildingbox, trafficbox, lengthfield, seedfield
        );
        createbtn.addActionListener(e -> fileController.handleCreate());
        savebtn.addActionListener(e -> fileController.handleSave());
        openbtn.addActionListener(e -> fileController.handleOpen());

        this.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                fileController.handleExit();
            }
        });

        this.setVisible(true);
    }
    public static void main(String[] args) {
        UIManager.put("Button.focus", new Color(0, 0, 0, 0));
        new ScenarioCreatorGUI();
    }
}
