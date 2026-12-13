package Project.Server;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path; 
import java.util.HashSet;
import java.util.Set;
import java.util.Collections;

import Project.Common.Constants;
import Project.Common.BoolPayload;
import Project.Common.PayloadType;
import Project.Common.HangmanPayload;
import Project.Common.LoggerUtil;
import Project.Common.Phase;
import Project.Common.TimedEvent;
import Project.Common.ValidationUtils;
import Project.Exceptions.ValidationException;


/**
 * Concrete game session scaffold based on the old GameRoom lifecycle.
 *
 * Commands currently supported from clients:
 * - /ready
 * - /turn <action>
 */
public class GameServer extends BaseGameServer {

    private static final int MIN_PLAYERS_TO_START = 2;
    private static final int READY_SECONDS = 30;
    private static final int ROUND_SECONDS = 30;
    private static final int MAX_ROUNDS = 3;
    private static final int TURN_SECONDS = 20;
    private static final String GAME_TAG = "[Game] ";

    private volatile Phase phase = Phase.INACTIVE;
    private volatile TimedEvent readyTimer;
    private volatile TimedEvent roundTimer;
    private volatile TimedEvent turnTimer;
    private volatile Long currentTurnPlayerId;
    private int roundNumber = 0;

    /**JA - 11/19/2026: Stores the Hangman words and guessing info. */
    private List <String> words = new ArrayList<>();
    private String hiddenWord = "";
    private String visibleWord = "";
    private Set <Character> guessedLetters = new HashSet<>();
    private int tries = 0; 
    private List<Long> turnOrder = new ArrayList<>();
    private static final int MAX_TRIES = 6; 
    private boolean wordFinished = false; 

    // ja692 - 12/12/2026 - Session options default to normal play.
    // ja692 - 12/12/2026 - Observers may opt back in by marking ready.
    private final Set<Long> spectators = new HashSet<>();
    private long creatorId = Constants.DEFAULT_CLIENT_ID;
    private boolean hardMode;
    private boolean removeStrike;

    /** ja692 - 12/12/2026 - Separate observers while a session exists. */
    // ja692 - 12/12/2026 - Distinguish observers from lobby players still deciding.
    protected boolean isSpectator(ServerThread client) {
        return phase != Phase.INACTIVE && spectators.contains(client.getClientId());
    }

    /** ja692 - 12/12/2026 - Only the creator may edit a pending game. */
    protected void handleSetting(ServerThread sender, BoolPayload setting) {
        if (phase != Phase.READY || !isActivePlayer(sender) || sender.getClientId() != creatorId) {
            unicastGameMessage(sender, "Only the creator can change settings during ready check.");
            unicastHangmanState(sender);
            return;
        }
        if (setting.getPayloadType() == PayloadType.HARD_MODE) {
            hardMode = setting.getValue();
        } else if (setting.getPayloadType() == PayloadType.REMOVE_STRIKE) {
            removeStrike = setting.getValue();
        }
        broadcastHangmanState();
    }

    /** JA- 11/19/26: Loads Hangman words based on the word.txt file */
    private void loadWords() {
        words.clear();

        try {
            List<String> lines = Files.readAllLines(Path.of("Project/Server/words.txt"));

            for (String line : lines) {
                String word = line.trim().toLowerCase();

                if (word.matches("[a-z]+")) {
                    words.add(word);
                }
            }
            if (words.size() < 5) { 
                throw new IllegalStateException("You need at least 5 words for this game");
            }

            LoggerUtil.INSTANCE.info("[Game] Loaded" + words.size() + "words. ");
        } catch (IOException e) {
            throw new IllegalStateException("Could not load Hangman words");
        }
    }

    // start region for lifecycle hook implementations
    // ja692 - 12/12/2026 - Late observers do not delay the running ready check.
    @Override
    protected void onSpectatorJoined(ServerThread client) {
        if (client == null) {
            return;
        }
        // ja692 - 12/12/2026: Sync availability to new clients.
        for (ServerThread player :
                Server.INSTANCE.getConnectedClientsSnapshot()) {

            Server.INSTANCE.unicast(client,
                target -> target.sendAwayStatus(
                    player.getClientId(), player.isAway()));
        }

        if (phase == Phase.INACTIVE) {
            return; // nothing to sync if the session isn't active
        }
        LoggerUtil.INSTANCE.info("[GameServer] Spectator joined: " + client.getDisplayName());
        spectators.add(client.getClientId());
        broadcastHangmanState();
        unicastGameMessage(client, "Joined as spectator. Current active players: " + getActivePlayerCount());
        unicastGameStateToJoiner(client);
    }

    /** ja692 - 12/12/2026 - Recheck even when a waiting client leaves. */
    @Override
    public void onClientRemoved(ServerThread client) {
        if (client != null) {
            spectators.remove(client.getClientId());
            super.onClientRemoved(client);
            checkReadyStatus(false);
        }
    }

    @Override
    protected void onPlayerJoined(ServerThread client) {
        if (client == null) {
            return;
        }
        if (phase == Phase.INACTIVE) {
            return; // nothing to sync if the session isn't active
        }
        LoggerUtil.INSTANCE.info("[GameServer] Player joined via ready: " + client.getDisplayName());
        unicastGameMessage(client, "Joined as active player. Waiting room status: "
                + getActivePlayerCount() + "/" + MIN_PLAYERS_TO_START + " ready.");
        if (phase != Phase.READY) {
            unicastGameStateToJoiner(client);
        }
        broadcastGameMessage(client.getDisplayName() + " joined active players.");
        broadcastGameMessage("Active players: " + getActivePlayerCount());
    }

    // ja692 - 12/12/2026 - Transfer ownership and advance a disconnected turn immediately.
    @Override
    protected void onPlayerLeft(ServerThread client) {
        if (client == null) {
            return;
        }

        LoggerUtil.INSTANCE.info("[GameServer] Player left: " + client.getDisplayName());
        turnOrder.remove(Long.valueOf(client.getClientId()));
        if (getActivePlayerCount() == 0) {
            resetReadyTimer();
            onSessionEnd();
            return;
        }
        if (phase == Phase.IN_PROGRESS && getActivePlayerCount() < MIN_PLAYERS_TO_START) {
            broadcastGameMessage("Not enough active players to continue.");
            onSessionEnd();
            return;
        }
        if (creatorId == client.getClientId()) {
            creatorId = turnOrder.get(0);
        }
        if (currentTurnPlayerId != null && currentTurnPlayerId == client.getClientId()) {
            onTurnEnd();
        } else {
            broadcastHangmanState();
        }
    }

    /**    
     * JA- 11/19/26
     * Starts a Hangman sessions and gets everything set up for the first word
     */

    // ja692 - 12/12/2026 - Start once per ready check and reset the three-round session.
    @Override
    protected synchronized void onSessionStart() {
        if (phase != Phase.READY) {
            return;
        }
        for (ServerThread client : Server.INSTANCE.getConnectedClientsSnapshot()) {
            if (!isActivePlayer(client)) {
                spectators.add(client.getClientId());
            }
        }
        LoggerUtil.INSTANCE.info("[GameServer] onSessionStart() start");
        resetReadyTimer();
        roundNumber = 0;
        wordFinished = false;
        
        //JA- Adding the load for the word list
        loadWords();

        //JA- Picks a random hidden word
        hiddenWord = words.get (new Random().nextInt(words.size()));

        //JA- Creates that underline design to show the blank letter
        visibleWord = "_".repeat(hiddenWord.length());

        //JA - Resets your tries and guessed letters too
        tries = 0;
        guessedLetters.clear();

        //JA- resets users scores
        for (ServerThread player : getActivePlayers()) {
            player.setPoints(0);
            broadcastPlayerPoints(player);
        }

        //JA- Changed Messages
        broadcastGameMessage("Time to Play Some Hangman!");
        broadcastGameMessage("The word for today: " + visibleWord);
        broadcastGameMessage("Attempts: " + tries + "/" + MAX_TRIES);

        //JA- 11/19/26- Give users turns to play
        turnOrder.clear();
        for (ServerThread player : getActivePlayers()) {
            turnOrder.add(player.getClientId());
        }

        Collections.sort(turnOrder);
        Collections.shuffle(turnOrder);

        broadcastGameMessage("Player turn order has been selected");
        
        LoggerUtil.INSTANCE.info("[GameServer] onSessionStart() end");
        onRoundStart();
    }

    /**
     * JA - 11/19/2026
     * Starts a new Hangman round and resets player turns.
     */

    // ja692 - 12/12/2026 - Count a round only when entering play from ready or evaluation.
    @Override
    protected synchronized void onRoundStart() {
        if (phase != Phase.READY && phase != Phase.EVALUATION) {
            return;
        }
        LoggerUtil.INSTANCE.info("[GameServer] onRoundStart() start");
        resetRoundTimer();
        phase = Phase.IN_PROGRESS; // toggle from READY or EVALUATION
        broadcastCurrentPhase();
       
       
        for (ServerThread player : getActivePlayers()) {
            player.setTurnTaken(false);
            broadcastTurnStatus(player.getClientId(), false);
        }

        //JA 11/19/26- Helps with the next rounds
        roundNumber++; 
       
        broadcastGameMessage("Hangman: Round " + roundNumber + " has started!");

        if (!wordFinished) {
            broadcastGameMessage("Your word for the day:" + visibleWord);
            broadcastGameMessage("Attempts: " + tries + "/" + MAX_TRIES);
        }

        LoggerUtil.INSTANCE.info("[GameServer] onRoundStart() end");
        
       //JA- 11/19/26- Needed so that the first player can take their turn
        onTurnStart();  
        
    }

    /**
     * JA - 11/19/2026
     * Starts next turn for Player when playing Hangman
     */

    // ja692 - 12/12/2026 - Pause without consuming rounds when everyone is away.
    @Override
    protected synchronized void onTurnStart() {
        LoggerUtil.INSTANCE.info("[GameServer] onTurnStart() start");
        resetTurnTimer();

        if (phase != Phase.IN_PROGRESS) {
            return;
        }

        //JA- 11/19/26 -Sees player who has not taken turn yet
        if (getActivePlayers().stream().allMatch(ServerThread::isAway)) {
            broadcastGameMessage("All players away. Waiting for a return.");
            broadcastHangmanState();
            return;
        }
        for (Long playerId : turnOrder) {
            ServerThread player = activePlayers.get(playerId);
            // ja692 - 12/12/2026: Skip away players.
            if (player != null && player.isAway()
                    && !player.isTurnTaken()) {

                player.setTurnTaken(true);

                broadcastTurnStatus(player.getClientId(), true);

                broadcastGameMessage(
                    player.getDisplayName() + " is away. Turn skipped.");

                continue;
            }

            if ( player != null && !player.isTurnTaken()) {
                currentTurnPlayerId = player.getClientId();

                if (wordFinished) {
                    startNewWord();
                }

                broadcastGameMessage("It's " + player.getDisplayName() + "'s turn to guess a letter.");
                broadcastGameMessage("Use /letter <letter> or /guess <word> to see if you can guess the word.");
                broadcastHangmanState();
                startTurnTimer();

                LoggerUtil.INSTANCE.info("[GameServer] onTurnStart() end");
                return;
            }
        }
        //JA 11/19/26- Once they get all turns, round ends
        onRoundEnd();

    }

    @Override
    protected synchronized void onTurnEnd() {
        LoggerUtil.INSTANCE.info("[GameServer] onTurnEnd() start");
        
        if (phase != Phase.IN_PROGRESS || currentTurnPlayerId == null) {
            return;
        }

        broadcastHangmanState();
        resetTurnTimer();

        //JA- 11/19/26 - Sees who is the last player whose turn just ended
        ServerThread player = activePlayers.get(currentTurnPlayerId);

        if (player != null && !player.isTurnTaken()) {
            player.setTurnTaken(true);
            broadcastTurnStatus(player.getClientId(), true);

            broadcastGameMessage(player.getDisplayName() + "'s turn has ended.");
        }

        currentTurnPlayerId = null;

        //JA 11/19/26- Checks to see if everyone finished their turns
        boolean allTaken = true; 

        for (ServerThread activePlayer : getActivePlayers()) {
            if (!activePlayer.isTurnTaken()) {
                allTaken = false;
                break;
            }
        }

        LoggerUtil.INSTANCE.info("[GameServer] onTurnEnd() end");
        if( allTaken) {
            onRoundEnd();
        } else {
            onTurnStart();
        }

    }
    
    /**
     * JA - 11/19/2026
     * Ends a Hangman round and shows score, so that it can
     * starts the next round or finishes the session.
     */

    @Override
    protected synchronized void onRoundEnd() {
        LoggerUtil.INSTANCE.info("[GameServer] onRoundEnd() start");

        //JA 11/19/26- Do not let round from ending more than once

        if (phase != Phase.IN_PROGRESS) {
            return;
        }

        phase = Phase.EVALUATION;
        broadcastCurrentPhase();

        resetRoundTimer();
        resetTurnTimer();
        currentTurnPlayerId = null;

        broadcastGameMessage("Round " + roundNumber + " has ended!");

        //JA 11/19/26 - Organize winners and get their names

        List<ServerThread> players = new ArrayList<>(getActivePlayers());
        players.sort((p1, p2) -> { 
            int result = Integer.compare(p2.getPoints(), p1.getPoints());

            if (result != 0) {
                return result;
            }

            return Long.compare(p1.getClientId(), p2.getClientId());
        });

        broadcastScoreboard("Round " + roundNumber + " Results", players);

        broadcastGameMessage("-----Scoreboard-----");

        for (ServerThread player : players) {
            broadcastGameMessage(player.getDisplayName() + ": " + player.getPoints() + " points");
        }

        broadcastGameMessage("--------------------");

        LoggerUtil.INSTANCE.info("GameServer onRoundEnd() end");

        //JA 11/19/26- Sees whether all rounds have finished
        if (roundNumber >= MAX_ROUNDS) {
            onSessionEnd();
        } else {
            onRoundStart();
        }

    }

    // ja692 - 12/12/2026 - Clear options and private state after posting final standings.
    // ja692 - 12/12/2026 - Clear an expired ready check without declaring winners.
    @Override
    protected synchronized void onSessionEnd() {
        if (phase == Phase.INACTIVE) {
            return;
        }
        LoggerUtil.INSTANCE.info("[GameServer] onSessionEnd() start");
        resetReadyTimer();
        resetTurnTimer();
        resetRoundTimer();
        wordFinished = false;

        currentTurnPlayerId = null;
        phase = Phase.INACTIVE;

        List<ServerThread> snapshot = new ArrayList<>(getActivePlayers());
        // ja692 - 12/11/2026: Break score ties consistently by ID.
        if (roundNumber > 0) {
            publishFinalResults(snapshot);
        }

        hardMode = false;
        removeStrike = false;
        creatorId = Constants.DEFAULT_CLIENT_ID;
        hiddenWord = "";
        visibleWord = "";
        guessedLetters.clear();
        tries = 0;
        turnOrder.clear();
        roundNumber = 0; 

        // reset player data and sync changes to clients before clearing active players,
        // so that clients have a chance to update any relevant UI (like ready status)
        // before being removed from the session
        for (ServerThread player : snapshot) {
            player.resetGameState();
        }
        // default client id is used as a reset trigger, no need to individually sync
        // resets for each property
        broadcastReadyStatus(Constants.DEFAULT_CLIENT_ID, false);
        clearActivePlayers();

        broadcastCurrentPhase();
        // ja692 - 12/11/2026: Reset the Hangman display after a session.
        broadcastHangmanState();

        broadcastGameMessage("Type /ready to join the next session.");
        LoggerUtil.INSTANCE.info("[GameServer] onSessionEnd() end");
    }

    /** ja692 - 12/12/2026 - Only games that entered play have final standings. */
    private void publishFinalResults(List<ServerThread> snapshot) {
        snapshot.sort((p1, p2) -> {
            int result = Integer.compare(p2.getPoints(), p1.getPoints());

            if (result != 0) {
                return result;
            }

            return Long.compare(p1.getClientId(), p2.getClientId());
        });

        broadcastScoreboard("FINAL RESULTS", snapshot);

        broadcastGameMessage("~~~~~ Final RESULTS ~~~~~");
        for (ServerThread player : snapshot) {
            broadcastGameMessage(player.getDisplayName() + ": " + player.getPoints() + " points");
        }
        broadcastGameMessage("~~~~~~~~~~~~~~~~~~~~~~~");

        //JA 11/19/26- Shows who won the game 
        if (snapshot.isEmpty()) { 
            broadcastGameMessage("No player has won the game.");

        } else { 
            int highestScore = snapshot.get(0).getPoints();
            List<String> winners = new ArrayList<>();

            for (ServerThread player :snapshot) {
                if (player.getPoints() == highestScore) {
                    winners.add(player.getDisplayName());
                }
            }

            if (winners.size() == 1) {
                broadcastGameMessage(winners.get(0) + " won with " + highestScore + " points!");
            } else {
                broadcastGameMessage("A tie! Between " + String.join(", ", winners) + " with " + highestScore + " points!");
            }
        }

        //JA 11/20/26
    }
    // end region for lifecycle hook implementations

    // Start region for timer handlers ===================================

    // ja692 - 12/12/2026 - Serialize expiry with client actions and ignore replaced timers.
    // ja692 - 12/12/2026 - Start the shared ready countdown once for the lobby.
    private synchronized void startReadyTimer(boolean resetOnTry) {
        if (phase != Phase.READY) {
            return;
        }
        if (resetOnTry) {
            resetReadyTimer();
        }
        if (readyTimer == null) {
            TimedEvent event = new TimedEvent(READY_SECONDS);
            readyTimer = event;
            event.setExpireCallback(() -> {
                synchronized (Server.INSTANCE) {
                    if (readyTimer == event && phase == Phase.READY) {
                        checkReadyStatus(true);
                    }
                }
            });
            Server.INSTANCE.sendOrDisconnect(client -> client.sendTimer(READY_SECONDS * 1000));
            readyTimer.setTickCallback(time -> LoggerUtil.INSTANCE.info("[GameServer] Ready timer: " + time));
            broadcastGameMessage(
                    "Ready check started. Session begins in " + READY_SECONDS + "s if enough players are ready.");
        }
    }

    // ja692 - 12/12/2026 - Clear the ready display before starting the turn clock.
    private synchronized void resetReadyTimer() {
        if (readyTimer != null) {
            readyTimer.cancel();
            readyTimer = null;
            Server.INSTANCE.sendOrDisconnect(client -> client.sendTimer(0));
        }
    }

    private synchronized void startRoundTimer() {
        roundTimer = new TimedEvent(ROUND_SECONDS, this::onRoundEnd);
        roundTimer.setTickCallback(time -> LoggerUtil.INSTANCE.info("[GameServer] Round timer: " + time));
    }

    private synchronized void resetRoundTimer() {
        if (roundTimer != null) {
            roundTimer.cancel();
            roundTimer = null;
        }
    }

    /**
     * ja692 - 12/11/2026
     * Starts the turn timer and synchronizes the client countdown.
     */
    // ja692 - 12/12/2026 - Serialize expiry with client actions and ignore replaced timers.
    // ja692 - 12/12/2026 - Only the current timer can expire a live turn.
    private synchronized void startTurnTimer() {
        TimedEvent event = new TimedEvent(TURN_SECONDS);
        turnTimer = event;
        event.setExpireCallback(() -> {
            synchronized (Server.INSTANCE) {
                if (turnTimer == event && phase == Phase.IN_PROGRESS) {
                    onTurnEnd();
                }
            }
        });

        turnTimer.setTickCallback(time ->
            LoggerUtil.INSTANCE.info(
                "[GameServer] Turn timer: " + time));

        Server.INSTANCE.sendOrDisconnect(
            client -> client.sendTimer(TURN_SECONDS * 1000));
    }

    /**
     * ja692 - 12/11/2026
     * Cancels the turn timer and clears the UI countdown.
     */
    private synchronized void resetTurnTimer() {
        if (turnTimer != null) {
            turnTimer.cancel();
            turnTimer = null;

            Server.INSTANCE.sendOrDisconnect(
                client -> client.sendTimer(0));
        }
    }

    // End region for timer handlers ===================================
    /** ja692 - 12/12/2026 - Start early on unanimous readiness or use the expiry minimum. */
    private synchronized void checkReadyStatus(boolean expired) {
        if (phase != Phase.READY) {
            return;
        }
        int ready = 0;
        boolean waiting = false;
        for (ServerThread client : Server.INSTANCE.getConnectedClientsSnapshot()) {
            if (client.isAway() || isSpectator(client)) {
                continue;
            }
            if (isActivePlayer(client)) {
                ready++;
            } else {
                waiting = true;
            }
        }
        if (ready >= MIN_PLAYERS_TO_START && (expired || !waiting)) {
            onSessionStart();
        } else if (expired) {
            broadcastGameMessage("Ready check expired: not enough ready players.");
            onSessionEnd();
        }
    }

    // start region for handle*() methods called by Server

    // ja692 - 12/12/2026 - Check eligibility and reward a solution without announcing the answer.
    protected void handleGuess(ServerThread sender, String letter) {
        if (sender.isAway()) {
            unicastGameMessage(sender,
                "You must return before guessing.");
            return;
        }
        try {
            ValidationUtils.requireParticipating(isActivePlayer(sender));
            ValidationUtils.requirePhase(phase, Phase.IN_PROGRESS);
            ValidationUtils.requireTurnNotTaken(sender.isTurnTaken());
            ValidationUtils.requireCurrentPlayer(currentTurnPlayerId, sender.getClientId());

            //JA 11/20/26 -Check if input within alphabet

            String word = ValidationUtils.requireValidTurnOption(letter);

            if (wordFinished) {
                unicastGameMessage(sender, "The word has been completed.");
                return;
            }

            //JA 11/20/26- Counts to see what letters are hidden still & rewards per find + bonus
            if (word.length() < 2 && hiddenWord.length() > 1) {
                unicastGameMessage(sender, "Use the letter grid for one letter.");
                return;
            }
            if (word.equals(hiddenWord)) {
                rewardCorrectGuess();
                int missingLetters = 0; 

                for (int i = 0; i < visibleWord.length(); i++) {
                    if (visibleWord.charAt(i) == '_') {
                        missingLetters++;
                    }
                }

                int pointsEarned = missingLetters + (missingLetters * 2); 

                sender.setPoints(sender.getPoints() + pointsEarned);
                broadcastPlayerPoints(sender); 

                // A solved word ends this turn without copying the secret into player state.
                wordFinished = true;

                broadcastGameMessage(sender.getDisplayName() + " solved the word for " + pointsEarned + " points.");
            } else { 
                //JA 11/20/26 - Getting wrong letter gets you a retry + a warning

                tries++; 

                broadcastGameMessage(sender.getDisplayName() + " guessed " + word + " incorrectly. 0 points.");
                broadcastGameMessage("Attempts: " + tries + "/" + MAX_TRIES);

                if (tries >= MAX_TRIES) { 
                    wordFinished = true;
                    broadcastGameMessage("You ran out of tries... no more.");

                }
            }

            onTurnEnd();


        } catch (ValidationException e) {
            LoggerUtil.INSTANCE.warning("[GameServer] " + e.getMessage());
            unicastGameMessage(sender, e.getMessage());
        }
        // ja692 - 12/12/2026: Prevent guesses while away.



    }

    /**
     * JA - 11/20/2026
     * Checks a letter and updates it.
     */
    
    // ja692 - 12/12/2026 - Check eligibility and score only newly revealed positions in hard mode.
    protected void handleLetter(ServerThread sender, String letter) { 
        if (sender.isAway()) {
            unicastGameMessage(sender,
                "You must return before guessing.");
            return;
        }
        try {
            ValidationUtils.requireParticipating(isActivePlayer(sender));
            ValidationUtils.requirePhase(phase, Phase.IN_PROGRESS);
            ValidationUtils.requireTurnNotTaken(sender.isTurnTaken());
            ValidationUtils.requireCurrentPlayer(currentTurnPlayerId, sender.getClientId());
            String input = ValidationUtils.requireValidTurnOption(letter);

            if (input.length() != 1) { 
                unicastGameMessage(sender, "Please just put in ONE letter.");
                return;
            }

            char guessedLetter = input.charAt(0);

            //JA 11/20/26 - Letters should only be used once, so reject already attempted ones
            if (!hardMode && guessedLetters.contains(guessedLetter)) {
                unicastGameMessage(sender, "That letter was already guessed.");
                return;
            }

            guessedLetters.add(guessedLetter);

            char[] updatedWord = visibleWord.toCharArray();
            int matches = 0;

            //JA 11/20/26- Once guessed right, letter gets revealed

            for (int i = 0; i < hiddenWord.length(); i++) {
                if (hiddenWord.charAt(i) == guessedLetter && updatedWord[i] == '_') {
                    updatedWord[i] = guessedLetter;
                    matches++;
                }
            }

            String attempt = hardMode ? "a letter" : "letter '" + guessedLetter + "'";
            if (matches > 0) {
                rewardCorrectGuess();
                visibleWord = new String(updatedWord);
                sender.setPoints(sender.getPoints() + matches);
                broadcastPlayerPoints(sender);

                broadcastGameMessage(sender.getDisplayName() + " guessed " + attempt
                        + " correctly for " + matches + " points.");
                if (!visibleWord.contains("_")) {
                    wordFinished = true;
                    broadcastGameMessage("Word completed!");
                }
            } else if (hiddenWord.indexOf(guessedLetter) >= 0) {
                broadcastGameMessage(sender.getDisplayName() + " found no new positions. 0 points.");
            } else {
                tries++;
                broadcastGameMessage(sender.getDisplayName() + " guessed " + attempt + " incorrectly. 0 points.");
                broadcastGameMessage("Attempts: " + tries + "/" + MAX_TRIES);

                if (tries >= MAX_TRIES) {
                    wordFinished = true;
                    broadcastGameMessage("No attempts left for this word.");
                }
            }

            onTurnEnd();

        } catch (ValidationException e) {
            LoggerUtil.INSTANCE.warning("[GameServer] " + e.getMessage());
            unicastGameMessage(sender, e.getMessage());
        }
        // ja692 - 12/12/2026: Prevent guesses while away.



    }

    private void startNewWord() { 
        hiddenWord = words.get(new Random().nextInt(words.size()));
        visibleWord = "_".repeat(hiddenWord.length());

        tries = 0;
        guessedLetters.clear();
        wordFinished = false;

        broadcastGameMessage("Time for the new word!");
        broadcastGameMessage("The word is: " + visibleWord);
        broadcastGameMessage("Attempts: " + tries + "/" + MAX_TRIES);
    }

    /**
     * ja692 - 12/12/2026
     * Updates player availability without removing the player.
     */
    // ja692 - 12/12/2026 - Resume the paused game when a participant returns.
    // ja692 - 12/12/2026 - Reevaluate available players on both away and return.
    public synchronized void handleAway(
            ServerThread sender, boolean away) {

        sender.setAway(away);

        Server.INSTANCE.sendOrDisconnect(
            client -> client.sendAwayStatus(
                sender.getClientId(), away));

        broadcastGameMessage(sender.getDisplayName()
                + (away ? " is now away." : " has returned."));

        if (phase == Phase.READY) {
            checkReadyStatus(false);
            return;
        }
        if (away && phase == Phase.IN_PROGRESS
                && currentTurnPlayerId != null
                && currentTurnPlayerId == sender.getClientId()) {
            onTurnEnd();
        } else if (!away && phase == Phase.IN_PROGRESS
                && currentTurnPlayerId == null && isActivePlayer(sender)) {
            onTurnStart();
        }
    }

    /**
     * Handles a player's ready action. Validates the action, registers them as an
     * active player, and starts the ready timer. Sends an error message back to the
     * player on failure.
     */
    // ja692 - 12/12/2026 - First ready player creates the game. Publish membership immediately.
    // ja692 - 12/12/2026 - Allow observers to opt in and start when all available players agree.
    public void handleReady(ServerThread sender) {
        try {
            ValidationUtils.requirePhaseAtMost(phase, Phase.READY);
            ValidationUtils.requireNotAlreadyReady(isActivePlayer(sender));
            if (sender.isAway()) {
                unicastGameMessage(sender, "Return before marking ready.");
                return;
            }
            spectators.remove(sender.getClientId());

            if (phase == Phase.INACTIVE) {
                creatorId = sender.getClientId();
                phase = Phase.READY;
                broadcastCurrentPhase();
            }

            sender.resetGameState();
            sender.setReady(true);
            if (addActivePlayer(sender)) {
                turnOrder.add(sender.getClientId());
                onPlayerJoined(sender);
                broadcastHangmanState();
            }

            broadcastReadyStatus(sender.getClientId(), true);
            broadcastGameMessage(sender.getDisplayName() + " is ready. (" + getActivePlayerCount() + " active)");
            startReadyTimer(false);
            checkReadyStatus(false);
        } catch (ValidationException e) {
            LoggerUtil.INSTANCE.warning("[GameServer] " + e.getMessage());
            unicastGameMessage(sender, e.getMessage());
        }
    }

    /**
     * Handles a player's turn action. Validates the action, records the turn, and
     * advances the game. Sends an error message back to the player on failure.
     */
    @Deprecated
    // ja692 - 12/12/2026 - Reject away attempts before validating the current turn.
    public void handleTurn(ServerThread sender, String action) {
        if (sender.isAway()) {
            unicastGameMessage(sender,
                "You must return before guessing.");
            return;
        }
        try {
            ValidationUtils.requireParticipating(isActivePlayer(sender));
            ValidationUtils.requirePhase(phase, Phase.IN_PROGRESS);
            ValidationUtils.requireTurnNotTaken(sender.isTurnTaken());
            ValidationUtils.requireCurrentPlayer(currentTurnPlayerId, sender.getClientId());
            ValidationUtils.requireValidTurnOption(action);

            // TODO: turn logic would go here, in this example we're just marking that we
            // took a turn
            // ValidationUtils.requireCurrentPlayer(currentTurnPlayerId,
            // sender.getClientId());

            sender.setTurnTaken(true);
            broadcastTurnStatus(sender.getClientId(), true);
            onTurnEnd();
        } catch (ValidationException e) {
            LoggerUtil.INSTANCE.warning("[GameServer] " + e.getMessage());
            unicastGameMessage(sender, e.getMessage());
        }
    }

    // end region for handle*() methods called by Server

    // start region for helper methods to send data to clients

     /**
     * ja692 - 12/11/2026
     * Synchronizes Hangman state with all connected clients.
     */
    // ja692 - 12/12/2026 - Build each recipient's state separately.
    private void broadcastHangmanState() {
        Server.INSTANCE.sendOrDisconnect(this::sendHangmanState);
    }

    /** ja692 - 12/12/2026 - Restore accepted state for a single client. */
    private void unicastHangmanState(ServerThread target) {
        Server.INSTANCE.unicast(target, this::sendHangmanState);
    }

    /** ja692 - 12/12/2026 - Omit private answers and hard-mode history at the source. */
    // ja692 - 12/12/2026 - Include server round limits and observer IDs with the board.
    private boolean sendHangmanState(ServerThread client) {
        long turnId = currentTurnPlayerId == null ? Constants.DEFAULT_CLIENT_ID : currentTurnPlayerId;
        String answer = isSpectator(client) && phase == Phase.IN_PROGRESS ? hiddenWord : "";
        return client.sendHangmanState(new HangmanPayload(visibleWord, tries,
                hardMode ? Set.of() : guessedLetters, turnId, turnOrder, creatorId,
                hardMode, removeStrike, answer, roundNumber, MAX_ROUNDS,
                phase == Phase.INACTIVE ? Set.of() : spectators));
    }

    /** ja692 - 12/12/2026 - Reward new matches once per accepted guess. */
    private void rewardCorrectGuess() {
        if (removeStrike && tries > 0) {
            tries--;
            broadcastGameMessage("One strike removed. Strikes: " + tries + "/" + MAX_TRIES);
        }
    }

    private void broadcastPointsReset() { // optional reset for specific property, but we'll leverage the READY reset as
                                          // a full reset for simplicity in this example
        Server.INSTANCE.sendOrDisconnect(serverThread -> serverThread.sendPlayerPoints(Constants.DEFAULT_CLIENT_ID, 0));
    }

    private void broadcastPlayerPoints(ServerThread player) {
        if (player == null) {
            return;
        }
        Server.INSTANCE.sendOrDisconnect(
                serverThread -> serverThread.sendPlayerPoints(player.getClientId(), player.getPoints()));
    }

    private void unicastPlayerPoints(ServerThread target, long clientId, int points) {
        if (target == null) {
            return;
        }
        Server.INSTANCE.unicast(target, serverThread -> serverThread.sendPlayerPoints(clientId, points));
    }

    private void unicastGuessConfirmation(ServerThread target, int guess) {
        Server.INSTANCE.unicast(target, serverThread -> serverThread.sendGuessConfirmation(guess));
    }

    /**
     * Sends the current phase plus all existing active players' ready, turn, and
     * points state to a newly joined player.
     */
    // ja692 - 12/12/2026 - Send the live board through the private state callback.
    // ja692 - 12/12/2026 - Synchronize the remaining ready or turn countdown.
    private void unicastGameStateToJoiner(ServerThread joiner) {
        if (joiner == null) {
            return;
        }
        unicastCurrentPhase(joiner);
        TimedEvent timer = phase == Phase.READY ? readyTimer : turnTimer;
        if (timer != null) {
            int remainingMillis = timer.getRemainingTime() * 1000;
            Server.INSTANCE.unicast(joiner, client -> client.sendTimer(remainingMillis));
        }

        List<ServerThread> snapshot = new ArrayList<>(getActivePlayers());
        
        for (ServerThread player : snapshot) {
            if (player.getClientId() == joiner.getClientId()) {
                continue;
            }
            unicastReadyStatus(joiner, player.getClientId(), player.isReady());
            unicastTurnStatus(joiner, player.getClientId(), player.isTurnTaken());
            unicastPlayerPoints(joiner, player.getClientId(), player.getPoints());
        }

        //JA 11/20/26- Gives later joiners the ability to see the current word and attempts

        if (phase == Phase.IN_PROGRESS || phase == Phase.EVALUATION) {
            unicastGameMessage(joiner, "===== Current GamePlay =====");
            unicastGameMessage(joiner, "Round: " + roundNumber + "/" + MAX_ROUNDS);
            // The board is sent separately, without logging letter history.
            unicastGameMessage(joiner, "Attempts: " + tries + "/" + MAX_TRIES);
        }

        if (currentTurnPlayerId != null) {
            ServerThread currentPlayer = activePlayers.get(currentTurnPlayerId);
            if (currentPlayer != null) {
                unicastGameMessage(joiner, "Current turn: " + currentPlayer.getDisplayName());
            }
        }

        // ja692 - 12/11/2026: Send the current Hangman display to late joiners.
        unicastHangmanState(joiner);

        unicastGameMessage(joiner, "You are spectating the game.");
        unicastGameMessage(joiner, "============================");
    }

    /** Sends the current game phase to all connected clients. */
    private void broadcastCurrentPhase() {
        Server.INSTANCE.sendOrDisconnect(serverThread -> serverThread.sendGamePhase(phase));
    }

    /** Sends the current game phase to a single client. */
    private void unicastCurrentPhase(ServerThread target) {
        Server.INSTANCE.unicast(target, serverThread -> serverThread.sendGamePhase(phase));
    }

    /** Notifies all connected clients of a player's ready status. */
    private void broadcastReadyStatus(long clientId, boolean isReady) {
        Server.INSTANCE.sendOrDisconnect(serverThread -> serverThread.sendReadyStatus(clientId, isReady));
    }

    /** Sends a player's ready status to a single client. */
    private void unicastReadyStatus(ServerThread target, long clientId, boolean isReady) {
        Server.INSTANCE.unicast(target, serverThread -> serverThread.sendReadyStatus(clientId, isReady));
    }

    /** Notifies all connected clients of a player's turn-taken status. */
    private void broadcastTurnStatus(long clientId, boolean hasTakenTurn) {
        Server.INSTANCE.sendOrDisconnect(serverThread -> serverThread.sendTurnStatus(clientId, hasTakenTurn));
    }

    /** Sends a player's turn-taken status to a single client. */
    private void unicastTurnStatus(ServerThread target, long clientId, boolean hasTakenTurn) {
        Server.INSTANCE.unicast(target, serverThread -> serverThread.sendTurnStatus(clientId, hasTakenTurn));
    }

    /**
     * ja692 - 12/11/2026
     * Sends ranked scores and leaders to the scoreboard panel.
     */
    private void broadcastScoreboard(String title,
            List<ServerThread> players) {

        StringBuilder results = new StringBuilder(title + "\n");

        if (!players.isEmpty()) {
            int highest = players.get(0).getPoints();
            List<String> leaders = new ArrayList<>();

            for (ServerThread player : players) {
                if (player.getPoints() == highest) {
                    leaders.add(player.getDisplayName());
                }
            }

            results.append("Leader(s): ")
                .append(String.join(", ", leaders))
                .append("\n\n");
        }

        int rank = 1;

        for (ServerThread player : players) {
            results.append(rank++)
                .append(". ")
                .append(player.getDisplayName())
                .append(": ")
                .append(player.getPoints())
                .append(" points\n");
        }

        broadcastGameMessage("[Scoreboard] " + results);
    }

    /** Sends a game message to all connected clients. */
    private void broadcastGameMessage(String message) {
        Server.INSTANCE.broadcast(null, GAME_TAG + message);
    }

    /** Sends a game message to a single client. */
    private void unicastGameMessage(ServerThread target, String message) {
        if (target == null) {
            return;
        }
        final String formatted = GAME_TAG + message;
        Server.INSTANCE.unicast(target, serverThread -> serverThread.sendMessage(formatted));
    }

    // end region for helper methods to send data to clients
}