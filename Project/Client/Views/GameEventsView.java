package Project.Client.Views;

import Project.Client.Interfaces.IGameFlowEvents;
import Project.Client.Interfaces.IGameTimerEvents;
import Project.Client.Interfaces.IMessageEvents;
import Project.Common.Phase;
import java.awt.BorderLayout;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.Timer;

/** Display game notices and the countdown below the game controls. */
public final class GameEventsView extends JPanel implements IMessageEvents, IGameFlowEvents, IGameTimerEvents {
    private static final int REFRESH_MS = 250;
    private static final long NANOS_PER_MILLISECOND = 1_000_000L;
    private static final long MILLIS_PER_SECOND = 1_000L;
    private static final long NO_END_TIME = 0L;
    private static final String NO_TIME_LABEL = "Time: --";

    private final Consumer<Runnable> updateView;
    private Phase lastPhase = Phase.INACTIVE;
    private final JTextArea messages = new JTextArea(5, 20);
    private final JTextArea scoreboard = new JTextArea(5, 18);
    private final JLabel timerLabel = new JLabel(NO_TIME_LABEL);
    private final Timer displayTimer = new Timer(REFRESH_MS, event -> updateTimerLabel());
    private long endTimeNanos = NO_END_TIME;

    /** Build the timer and scrolling game log on the EDT. */
    public GameEventsView(Consumer<Runnable> updateView) {
        super(new BorderLayout());
        this.updateView = updateView;
        setBorder(BorderFactory.createTitledBorder("Game events"));
        messages.setEditable(false);
        messages.setLineWrap(true);
        messages.setWrapStyleWord(true);
        add(timerLabel, BorderLayout.NORTH);
        scoreboard.setEditable(false);
        scoreboard.setFont(new java.awt.Font(
            "SansSerif", java.awt.Font.PLAIN, 14));
        scoreboard.setLineWrap(true);
        scoreboard.setWrapStyleWord(true);

        JScrollPane scoreScroll = new JScrollPane(scoreboard);
        scoreScroll.setBorder(
            BorderFactory.createTitledBorder("Leaderboard"));

        JPanel results = new JPanel(new java.awt.GridLayout(1, 2, 5, 5));

        results.add(scoreScroll);
        results.add(new JScrollPane(messages));

        add(results, BorderLayout.CENTER);
    }

    /**
     * ja692 - 12/11/2026
     * Displays game messages and preserves the latest scoreboard.
     */
    @Override
    public void onMessage(String message, boolean showInChat) {
        if (!showInChat) {
            updateView.accept(() -> {
                String tag = "[Game] [Scoreboard] ";
                int index = message.indexOf(tag);

                if (index >= 0) {
                    scoreboard.setText(
                        message.substring(index + tag.length()));
                    scoreboard.setCaretPosition(0);
                } else {
                    append(message);
                }
            });
        }
    }

    /** Announce phase changes and clear the countdown when play stops. */
    // ja692 - 12/12/2026 - Retain final results until the next ready check.
    @Override
    public void onGamePhaseUpdated(Phase phase) {
        updateView.accept(() -> {
            if (phase != lastPhase) {
                append("Phase: " + phase);
                if (phase == Phase.READY || (phase == Phase.IN_PROGRESS && lastPhase == Phase.INACTIVE)) {
                    scoreboard.setText("");
                }
                lastPhase = phase;
            }
            if (phase == Phase.INACTIVE || phase == Phase.EVALUATION) {
                showTime(0);
            }
        });
    }

    /**
     * ja692 - 12/11/2026
     * Displays the current player's turn in Game Events.
     */
    @Override
    public void onCurrentTurnUpdated(long id, String name) {
        updateView.accept(() -> {
            append("Current turn: " + name);
        });
    }

    /** Refresh the local countdown from the server's remaining time on the EDT. */
    @Override
    public void onTimerChanged(int remainingMillis) {
        updateView.accept(() -> showTime(remainingMillis));
    }

    /** Display a notice and scroll to the latest line. */
    private void append(String message) {
        messages.append(message + System.lineSeparator());
        messages.setCaretPosition(messages.getDocument().getLength());
    }

    /** Reset or restart just the visual countdown from the server's remaining time. */
    public void showTime(int remainingMillis) {
        if (remainingMillis <= 0) {
            endTimeNanos = NO_END_TIME;
            displayTimer.stop();
        } else {
            endTimeNanos = System.nanoTime() + remainingMillis * NANOS_PER_MILLISECOND;
            displayTimer.start();
        }
        updateTimerLabel();
    }

    /** Clear the notices and stop the timer when leaving the connection. */
    public void clear() {
        lastPhase = Phase.INACTIVE;
        messages.setText("");
        scoreboard.setText("");
        showTime(0);
    }

    /** Refresh the local approximation without sending a network message. */
    // ja692 - 12/12/2026 - Identify which server countdown is running.
    private void updateTimerLabel() {
        if (endTimeNanos == NO_END_TIME) {
            timerLabel.setText(NO_TIME_LABEL);
            return;
        }
        long left = Math.max(0, (endTimeNanos - System.nanoTime()) / NANOS_PER_MILLISECOND);
        String label = lastPhase == Phase.READY ? "Ready check: " : "Turn: ";
        timerLabel.setText(label + ((left + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND) + "s approx.");
        if (left == 0) {
            displayTimer.stop();
        }
    }
}