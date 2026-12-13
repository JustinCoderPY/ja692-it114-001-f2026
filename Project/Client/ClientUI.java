package Project.Client;

import Project.Client.Interfaces.IConnectionEvents;
import Project.Client.Views.ChatView;
import Project.Client.Views.ConnectionView;
import Project.Client.Views.GameEventsView;
import Project.Client.Views.GameView;
import Project.Client.Views.UserDetailsView;
import Project.Client.Views.UserListView;
import Project.Common.Constants;
import Project.Common.Phase;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import java.util.function.LongSupplier;

/** Navigate the Swing screens, forward user actions, and respond to connection events. */
public final class ClientUI extends JPanel implements IConnectionEvents {
    // ja692 - 12/11/2026: Hangman window title.
private static final String WINDOW_TITLE = "Hangman by ja692";
    private static final String CONNECTION_CARD = "connection";
    private static final String DETAILS_CARD = "details";
    private static final String GAME_CARD = "game";
    private static final Dimension START_SIZE = new Dimension(1100, 720);
    private static final Dimension MIN_SIZE = new Dimension(850, 580);
    // ja692 - 12/11/2026: Compact login window dimensions.
    private static final Dimension LOGIN_SIZE = new Dimension(460, 280);
    private static final Dimension LOGIN_MIN_SIZE = new Dimension(400, 240);
    private static final int INVALID_PORT = 0;

    private final Client client = Client.INSTANCE;
    private final ExecutorService actions = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "client-ui-actions");
        thread.setDaemon(true);
        return thread;
    });
    private final CardLayout screenLayout = new CardLayout();
    private final JPanel screens = new JPanel(screenLayout);
    private final ConnectionView connectionView = new ConnectionView(this::showUserDetails);
    private final UserDetailsView userDetailsView = new UserDetailsView(
            () -> screenLayout.show(screens, CONNECTION_CARD), this::connectFromFields);
    private final ChatView chatView = new ChatView(this::updateView, text -> enqueue(() -> send(() -> client.sendChat(text))));
    // ja692 - 12/11/2026: Connect roster and away controls.
    private final UserListView users = new UserListView(
            this::updateView,
            client::getClientId,
            away -> enqueue(() -> send(() -> client.sendAway(away))));
    private final GameEventsView events = new GameEventsView(this::updateView);
    
    // ja692 - 12/11/2026: Connect Hangman controls to client actions.
    // ja692 - 12/12/2026 - Send ready options on the existing action queue.
    private final GameView game = new GameView(
        this::updateView,
        () -> client.getClientId(),
        () -> enqueue(() -> send(client::sendReady)),
        (type, value) -> enqueue(() -> send(() -> client.sendSetting(type, value))),
        (String letter) -> enqueue(() -> send(() -> client.sendLetter(letter))),
        (String word) -> enqueue(() -> send(() -> client.sendGuess(word))));
    // ja692 - 12/11/2026: Store the selected server address.
    private String selectedHost;
    private int selectedPort;
    private boolean closed;

    /** Assemble the connection, identity, and chat-and-game cards on the EDT. */
    public ClientUI() {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Construct ClientUI on the EDT");
        }
        setLayout(new BorderLayout());
        screens.add(connectionView, CONNECTION_CARD);
        screens.add(userDetailsView, DETAILS_CARD);
        screens.add(buildChatGameView(), GAME_CARD);
        add(screens, BorderLayout.CENTER);
        screenLayout.show(screens, CONNECTION_CARD);
    }

    /** Put the chat and roster alongside the game and its event feed. */
    // ja692 - 12/12/2026 - Leave room for status badges beside the chat.
    private JPanel buildChatGameView() {
        JPanel chat = new JPanel(new BorderLayout(6, 6));
        users.setPreferredSize(new Dimension(185, 120));
        chat.add(users, BorderLayout.WEST);
        chat.add(chatView, BorderLayout.CENTER);
        JSplitPane gameWithEvents = new JSplitPane(
                JSplitPane.VERTICAL_SPLIT, game, events);

        gameWithEvents.setResizeWeight(0.60);
        gameWithEvents.setDividerLocation(400);

        game.setMinimumSize(new Dimension(0, 300));
        events.setMinimumSize(new Dimension(0, 150));
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, chat, gameWithEvents);
        split.setResizeWeight(0.35);
        split.setDividerLocation(420);

        JPanel combined = new JPanel(new BorderLayout());
        JButton disconnect = new JButton("Disconnect");
        disconnect.addActionListener(event -> enqueue(client::disconnectClient));
        JPanel bar = new JPanel();
        bar.add(disconnect);
        combined.add(bar, BorderLayout.NORTH);
        combined.add(split, BorderLayout.CENTER);
        return combined;
    }

    /** Attach once after constructing the frame and register a close cleanup. */
    public void showWindow() {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Show ClientUI on the EDT");
        }
        JFrame frame = new JFrame(WINDOW_TITLE);
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.setContentPane(this);
        frame.setMinimumSize(LOGIN_MIN_SIZE);
        frame.setSize(LOGIN_SIZE);
        frame.setLocationRelativeTo(null);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                closeView();
            }
        });
        registerCallbacks();
        frame.setVisible(true);
    }

    /** Register each view before opening a socket. */
    void registerCallbacks() {
        client.registerCallback(this);
        client.registerCallback(chatView);
        client.registerCallback(users);
        client.registerCallback(game);
        client.registerCallback(events);
    }

    /** Detach this view and close only the connection it still observes. */
    void closeView() {
        if (closed) {
            return;
        }
        closed = true;
        events.showTime(0);
        actions.execute(client.unregisterForClose(this, chatView, users, game, events));
        actions.shutdown();
    }

    /**
     * ja692 - 12/11/2026
     * Stores the validated server address and opens the name screen.
     */
    private void showUserDetails(String host, Integer port) {
        selectedHost = host;
        selectedPort = port;

        connectionView.clearError();
        screenLayout.show(screens, DETAILS_CARD);
    }

    /**
     * ja692 - 12/11/2026
     * Connects using the validated name and server address.
     */
    private void connectFromFields(String name) {
        userDetailsView.clearError();

        enqueue(() -> {
            try {
                if (!client.connectToServer(
                        name, selectedHost, selectedPort)) {
                    showConnectionError(
                        "Check the name and server address.");
                }
            } catch (IOException e) {
                showConnectionError(
                    "Connection failed: " + e.getMessage());
            }
        });
    }

    /** Leave the name screen open so the user can retry a failed connection. */
    private void showConnectionError(String message) {
        updateView(() -> userDetailsView.setError(message));
    }

    private interface Sending { void run() throws IOException; }

    /** Queue one ordered socket action from a Swing control.
     * @param command socket action to queue
     */
    private void send(Sending command) {
        try {
            command.run();
        } catch (IOException e) {
            events.onMessage("Send failed: " + e.getMessage(), false);
            client.disconnectClient();
        }
    }

    /** All UI-triggered network operations use this one ordered worker. */
    void enqueue(Runnable action) {
        if (!closed) {
            actions.execute(action);
        }
    }

    /** Queue one widget update and ignore callbacks for a closed view.
     * @param update short Swing work to run on the EDT
     */
    private void updateView(Runnable update) {
        SwingUtilities.invokeLater(() -> {
            if (!closed) {
                update.run();
            }
        });
    }

    /** Update the window title and switch screens after a connection event. */
    @Override
    public void onConnectionChanged(boolean connected, String clientName) {
        updateView(() -> {
            // ja692 - 12/11/2026: Resize window based on connection state.
            if (getTopLevelAncestor() instanceof JFrame frame) {
                frame.setTitle(connected
                        ? WINDOW_TITLE + " - " + clientName
                        : WINDOW_TITLE);

                frame.setMinimumSize(connected ? MIN_SIZE : LOGIN_MIN_SIZE);
                frame.setSize(connected ? START_SIZE : LOGIN_SIZE);
                frame.setLocationRelativeTo(null);
            }
            if (!connected) {
                users.showPlayers(Constants.DEFAULT_CLIENT_ID, List.of());
                game.showPhase(Phase.INACTIVE);
                chatView.clear();
                events.clear();

                // ja692 - 12/11/2026: Reset connection forms.
                userDetailsView.clearError();
                connectionView.clearError();
            }
            screenLayout.show(screens, connected ? GAME_CARD : CONNECTION_CARD);
        });
    }

    /** Start the GUI on the EDT while retaining the terminal entry point. */
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new ClientUI().showWindow());
    }
}