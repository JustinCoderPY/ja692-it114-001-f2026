package Project.Common;

import java.util.HashSet;
import java.util.Set;
import java.util.List;

/**
 * ja692 - 12/11/2026
 * Gets accepted Hangman state from server to client.
 */
public class HangmanPayload extends Payload {

    private String visibleWord;
    private int strikes;
    private Set<Character> guessedLetters;
    private long currentTurnId;

    private final List<Long> turnOrder;
    private final long creatorId;
    private final boolean hardMode;
    private final boolean removeStrike;
    private final String spectatorWord;
    private final int roundNumber;
    private final int maxRounds;
    private final Set<Long> spectators;

    // ja692 - 12/12/2026 - Snapshot the accepted roster, settings and recipient view.
    // ja692 - 12/12/2026 - Copy the server round and observer list for this update.
    public HangmanPayload(String visibleWord, int strikes,
            Set<Character> guessedLetters, long currentTurnId,
            List<Long> turnOrder, long creatorId, boolean hardMode,
            boolean removeStrike, String spectatorWord,
            int roundNumber, int maxRounds, Set<Long> spectators) {
        this.roundNumber = roundNumber;
        this.maxRounds = maxRounds;
        this.spectators = Set.copyOf(spectators);
        this.turnOrder = List.copyOf(turnOrder);
        this.creatorId = creatorId;
        this.hardMode = hardMode;
        this.removeStrike = removeStrike;
        this.spectatorWord = spectatorWord;

        setPayloadType(PayloadType.HANGMAN_STATE);

        this.visibleWord = visibleWord;
        this.strikes = strikes;
        this.guessedLetters = new HashSet<>(guessedLetters);
        this.currentTurnId = currentTurnId;
    }

    public String getVisibleWord() {
        return visibleWord;
    }

    public int getStrikes() {
        return strikes;
    }

    public Set<Character> getGuessedLetters() {
        return new HashSet<>(guessedLetters);
    }

    public long getCurrentTurnId() {
        return currentTurnId;
    }

    /** ja692 - 12/12/2026 - Active IDs in server order. */
    public List<Long> getTurnOrder() {
        return turnOrder;
    }

    /** ja692 - 12/12/2026 - Owner of the ready check. */
    public long getCreatorId() {
        return creatorId;
    }

    /** ja692 - 12/12/2026 - Whether letter history is hidden. */
    public boolean isHardMode() {
        return hardMode;
    }

    /** ja692 - 12/12/2026 - Whether correct guesses remove strikes. */
    public boolean isRemoveStrike() {
        return removeStrike;
    }

    /** ja692 - 12/12/2026 - Empty for players and outside play. */
    public String getSpectatorWord() {
        return spectatorWord;
    }

    /** ja692 - 12/12/2026 - Zero while outside gameplay. */
    public int getRoundNumber() {
        return roundNumber;
    }

    /** ja692 - 12/12/2026 - Server session limit. */
    public int getMaxRounds() {
        return maxRounds;
    }

    /** ja692 - 12/12/2026 - Observers excluded from the ready check. */
    public Set<Long> getSpectators() {
        return spectators;
    }
}
