package Project.Client.Interfaces;

import Project.Common.HangmanPayload;

/**
 * ja692 - 12/11/2026
 * Callback for accepted Hangman state updates.
 */
public interface IHangmanEvents extends IGameEvents {

    void onHangmanStateUpdated(HangmanPayload payload);
}