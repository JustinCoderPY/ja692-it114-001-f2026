package Project.Client.Views;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.BasicStroke;
import java.awt.RenderingHints;
import javax.swing.JPanel;

/**
 * ja692 - 12/11/2026
 * Draws the Hangman figure based on the server's strike count.
 */
public final class HangmanPanel extends JPanel {

    private int strikes = 0;

    public HangmanPanel() {
        setPreferredSize(new Dimension(240, 230));
        setBackground(Color.WHITE);
    }

    /**
     * ja692 - 12/11/2026
     * Updates the graphic using the accepted strike count.
     */
    public void setStrikes(int strikes) {
        this.strikes = Math.max(0, Math.min(strikes, 6));
        repaint();
    }

    /**
     * ja692 - 12/11/2026
     * Draws the hanger and six possible body parts.
     */
    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);

        Graphics2D g2 = (Graphics2D) g.create();

        g2.setRenderingHint(
            RenderingHints.KEY_ANTIALIASING,
            RenderingHints.VALUE_ANTIALIAS_ON
        );
        // ja692 - 12/11/2026: Scale the drawing to fit the available space.
        double scale = Math.min(getWidth() / 240.0,
                                getHeight() / 230.0);

        g2.translate(
            (getWidth() - 240 * scale) / 2,
            (getHeight() - 230 * scale) / 2
        );

        g2.scale(scale, scale);

        g2.setStroke(new BasicStroke(4));
        g2.setColor(Color.DARK_GRAY);

        // The hanger
        g2.drawLine(30, 210, 180, 210);
        g2.drawLine(60, 210, 60, 20);
        g2.drawLine(60, 20, 150, 20);
        g2.drawLine(150, 20, 150, 45);

        g2.setColor(Color.RED);

        // Head
        if (strikes >= 1)
            g2.drawOval(130, 45, 40, 40);

        // Body
        if (strikes >= 2)
            g2.drawLine(150, 85, 150, 145);

        // Left arm
        if (strikes >= 3)
            g2.drawLine(150, 100, 115, 125);

        // Right arm
        if (strikes >= 4)
            g2.drawLine(150, 100, 185, 125);

        // Left leg
        if (strikes >= 5)
            g2.drawLine(150, 145, 120, 190);

        // Right leg
        if (strikes >= 6)
            g2.drawLine(150, 145, 180, 190);

        g2.dispose();
    }
}