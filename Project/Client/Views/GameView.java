package Project.Client.Views;

import Project.Client.Interfaces.IGameFlowEvents;
import Project.Client.Interfaces.IPlayerEvents;
import Project.Common.User;
import Project.Common.PayloadType;
import java.util.function.BiConsumer;
import Project.Common.Phase;
import Project.Common.Constants;
import Project.Client.Interfaces.IHangmanEvents;
import Project.Common.HangmanPayload;

import java.awt.*;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import javax.swing.*;

/**
 * ja692 - 12/11/2026
 * Shows the hangman game itself, with an addition of the players choices.
 */
public final class GameView extends JPanel
        implements IGameFlowEvents, IPlayerEvents, IHangmanEvents {

    private final Consumer<Runnable> updateView;
    private final LongSupplier localId;

    private final HangmanPanel hangman = new HangmanPanel();

    private final JLabel phaseLabel = new JLabel("Phase: INACTIVE");
    private final JLabel turnLabel = new JLabel("Current turn: none");
    private final JLabel wordLabel = new JLabel("Waiting for word...");
    private final JLabel strikeLabel = new JLabel("Strikes: 0/6");

    private final JButton readyButton = new JButton("Mark Ready");
    private final JButton[] letterButtons = new JButton[26];

    private final JTextField wordInput = new JTextField(12);
    private final JButton guessButton = new JButton("Guess Word");

    private Phase phase = Phase.INACTIVE;
    private long currentTurnId = Constants.DEFAULT_CLIENT_ID;
    private boolean ready = false;
    private boolean away = false;
    private boolean participating;
    private long creatorId = Constants.DEFAULT_CLIENT_ID;
    private final JCheckBox hard = new JCheckBox("Hard mode");
    private final JCheckBox reward = new JCheckBox("Correct guess: -1 strike");
    private final JLabel answer = new JLabel();
    private boolean hardMode = false;
    private Set<Character> guessedLetters = Set.of();

    /**
     * ja692 - 12/11/2026
     * Builds the Hangman controls and display.
     */
    // ja692 - 12/12/2026 - Request ready options and reserve a separate spectator answer label.
    public GameView(
            Consumer<Runnable> updateView,
            LongSupplier localId,
            Runnable markReady,
            BiConsumer<PayloadType, Boolean> setting,
            Consumer<String> guessLetter,
            Consumer<String> guessWord) {

        super(new BorderLayout(6, 6));

        this.updateView = updateView;
        this.localId = localId;

        setBorder(BorderFactory.createTitledBorder("Hangman"));

        JPanel status = new JPanel(new GridLayout(0, 1));
        status.add(phaseLabel);
        status.add(turnLabel);
        JPanel options = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        options.add(readyButton);
        options.add(hard);
        options.add(reward);
        status.add(options);
        hard.addActionListener(e -> {
            setting.accept(PayloadType.HARD_MODE, hard.isSelected());
            hard.setSelected(hardMode);
        });
        reward.addActionListener(e -> {
            setting.accept(PayloadType.REMOVE_STRIKE, reward.isSelected());
            reward.setSelected(!reward.isSelected());
        });
        answer.setHorizontalAlignment(SwingConstants.CENTER);


        add(status, BorderLayout.NORTH);

        readyButton.addActionListener(e -> markReady.run());

        // Hangman drawing and word display
        JPanel display = new JPanel(new BorderLayout());

        wordLabel.setFont(new Font("Monospaced", Font.BOLD, 20));
        wordLabel.setHorizontalAlignment(SwingConstants.CENTER);
        strikeLabel.setHorizontalAlignment(SwingConstants.CENTER);

        JPanel wordPanel = new JPanel(new GridLayout(2, 1));
        wordPanel.add(wordLabel);
        wordPanel.add(strikeLabel);

        display.add(answer, BorderLayout.NORTH);
        display.add(hangman, BorderLayout.CENTER);
        display.add(wordPanel, BorderLayout.SOUTH);

        // Letter guessing grid
        JPanel controls = new JPanel(new BorderLayout(5, 5));
        JPanel letters = new JPanel(new GridLayout(4, 7, 4, 4));

        for (int i = 0; i < 26; i++) {
            String letter = String.valueOf((char) ('A' + i));

            JButton button = new JButton(letter);
            button.setMargin(new Insets(4, 4, 4, 4));

            button.addActionListener(e ->
                guessLetter.accept(letter.toLowerCase())
            );

            letterButtons[i] = button;
            letters.add(button);
        }

        controls.add(letters, BorderLayout.CENTER);

        // One word guessing input
        JPanel fullWord = new JPanel(new BorderLayout(4, 0));

        fullWord.add(wordInput, BorderLayout.CENTER);
        fullWord.add(guessButton, BorderLayout.EAST);

        guessButton.addActionListener(e -> {
            String word = wordInput.getText().trim();

            if (!word.isEmpty()) {
                guessWord.accept(word);
                wordInput.setText("");
            }
        });

        wordInput.addActionListener(e -> guessButton.doClick());

        controls.add(fullWord, BorderLayout.SOUTH);
        // ja692 - 12/11/2026: Display drawing and controls side by side.
        JPanel gameplay = new JPanel(new GridLayout(1, 2, 10, 5));

        gameplay.add(display);
        gameplay.add(controls);

        add(gameplay, BorderLayout.CENTER);

        updateControls();
    }

    /**
     * ja692 - 12/11/2026
     * Updates the interface when the server changes phase.
     */
    @Override
    public void onGamePhaseUpdated(Phase phase) {
        updateView.accept(() -> showPhase(phase));
    }

    /**
     * ja692 - 12/11/2026
     * Shows the current phase and resets inactive gameplay.
     */
    // ja692 - 12/12/2026 - Clear private information and options when leaving a session.
    public void showPhase(Phase phase) {
        this.phase = phase;
        phaseLabel.setText("Phase: " + phase);

        if (phase == Phase.INACTIVE || phase == Phase.READY) {
            currentTurnId = Constants.DEFAULT_CLIENT_ID;
            turnLabel.setText("Current turn: none");

            showHangmanState("", 0, Set.of(), false);
        }

        if (phase == Phase.INACTIVE) {
            ready = false;
            participating = false;
            creatorId = Constants.DEFAULT_CLIENT_ID;
            answer.setText("");
            wordInput.setText("");
            reward.setSelected(false);
            hard.setSelected(false);
        }

        updateControls();
    }

    /**
     * ja692 - 12/11/2026
     * Shows the current turn received from the server.
     */
    @Override
    public void onCurrentTurnUpdated(long id, String name) {
        updateView.accept(() -> {
            currentTurnId = id;
            turnLabel.setText("Current turn: " + name);
            updateControls();
        });
    }

    /**
     * ja692 - 12/11/2026
     * Shows local participation from server player data.
     */
    @Override
    public void onPlayersUpdated(Map<Long, User> players) {
        long id = localId.getAsLong();

        updateView.accept(() -> {
            User player = players.get(id);
            ready = player != null && player.isReady();
            away = player != null && player.isAway();
            updateControls();
        });
    }

    /**
     * ja692 - 12/11/2026
     * Updates Hangman controls using the server's accepted state.
     */
    // ja692 - 12/12/2026 - Render only the answer and settings supplied for this client.
    // ja692 - 12/12/2026 - Display the round and limit supplied by the server.
    @Override
    public void onHangmanStateUpdated(HangmanPayload payload) {
        updateView.accept(() -> {
            if (payload.getRoundNumber() > 0) {
                phaseLabel.setText("Phase: " + phase + "     Round "
                        + payload.getRoundNumber() + "/" + payload.getMaxRounds());
            }
            creatorId = payload.getCreatorId();
            participating = payload.getTurnOrder().contains(localId.getAsLong());
            hard.setSelected(payload.isHardMode());
            reward.setSelected(payload.isRemoveStrike());
            String secret = payload.getSpectatorWord();
            answer.setText(secret.isEmpty() ? "" : "Spectator answer: " + secret);
            showHangmanState(
                payload.getVisibleWord(),
                payload.getStrikes(),
                payload.getGuessedLetters(),
                payload.isHardMode()
            );
        });
    }

    /**
     * ja692 - 12/11/2026
     * Renders accepted Hangman state.
     */
    public void showHangmanState(
            String word,
            int strikes,
            Set<Character> guessed,
            boolean hardMode) {

        this.hardMode = hardMode;
        this.guessedLetters = Set.copyOf(guessed);

        wordLabel.setText(word.isEmpty()
                ? "Waiting for word..." : word);

        strikeLabel.setText("Strikes: " + strikes + "/6");

        hangman.setStrikes(strikes);

        updateControls();
    }

    /**
     * ja692 - 12/11/2026
     * Turns on controls based on phase, turn and game settings.
     */
    // ja692 - 12/12/2026 - Limit settings to the creator and guesses to the eligible player.
    // ja692 - 12/12/2026 - Require a return before marking ready.
    private void updateControls() {

        boolean canEdit = phase == Phase.READY && participating && creatorId == localId.getAsLong();
        hard.setEnabled(canEdit);
        reward.setEnabled(canEdit);
        boolean canPlay = phase == Phase.IN_PROGRESS && participating && !away
                && currentTurnId != Constants.DEFAULT_CLIENT_ID
                && currentTurnId == localId.getAsLong();

        readyButton.setEnabled(
            (phase == Phase.INACTIVE || phase == Phase.READY)
            && !away && !ready
        );

        readyButton.setText(ready ? "Ready!" : "Mark Ready");

        for (int i = 0; i < letterButtons.length; i++) {
            char letter = (char) ('a' + i);

            letterButtons[i].setEnabled(
                canPlay && (hardMode
                    || !guessedLetters.contains(letter))
            );
        }

        wordInput.setEnabled(canPlay);
        guessButton.setEnabled(canPlay);
    }
}