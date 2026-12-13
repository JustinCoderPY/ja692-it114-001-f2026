package Project.Client.Views;

import Project.Client.Interfaces.IPlayerEvents;
import Project.Common.User;
import Project.Common.Constants;
import Project.Common.HangmanPayload;
import Project.Client.Interfaces.IHangmanEvents;
import java.awt.BorderLayout;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.DefaultListModel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.util.Map;
import java.util.Comparator;
import java.util.function.LongSupplier;

/** Display public names, turn status, points and hand sizes. */
public final class UserListView extends JPanel implements IPlayerEvents, IHangmanEvents {
    private java.util.Set<Long> spectators = java.util.Set.of();
    private List<Long> order = List.of();
    private long current = Constants.DEFAULT_CLIENT_ID;
    
    private final Consumer<Runnable> updateView;
    private final LongSupplier localId;
    private final DefaultListModel<User> rows = new DefaultListModel<>();
    private final JButton awayButton = new JButton("Mark Away");
    private boolean away;

    /**
     * Build the roster and wire its button to the local user's Away request.
     * @param updateView runs component changes on Swing's EDT
     * @param requestAway sends the requested presence value
     */
    // ja692 - 12/12/2026 - Mark the current turn and separate spectator rows.
    // ja692 - 12/12/2026 - Use explicit observer status while lobby players mark ready.
    public UserListView(Consumer<Runnable> updateView,LongSupplier localId, Consumer<Boolean> requestAway) {
        super(new BorderLayout());
        this.updateView = updateView;
        this.localId = localId;
        setBorder(BorderFactory.createTitledBorder("Users"));
        JList<User> list = new JList<>(rows);
        UserListItem renderer = new UserListItem();
        list.setCellRenderer((view, user, index, selected, focused) -> {
            long id = user.getClientId();
            renderer.bind(user, id == localId.getAsLong(),
                    spectators.contains(id), id == current);
            return renderer;
        });

        list.setToolTipText("Turn order first, then spectators. R = ready, T = acted.");
        add(new JScrollPane(list), BorderLayout.CENTER);
        awayButton.setEnabled(false);
        awayButton.addActionListener(event -> requestAway.accept(!away));
        add(awayButton, BorderLayout.SOUTH);
    }

    /**
     * ja692 - 12/11/2026
     * Refreshes the roster using accepted player information.
     */
    // ja692 - 12/12/2026 - Apply user changes on the Swing thread.
    @Override
    public void onPlayersUpdated(Map<Long, User> players) {
        updateView.accept(() -> showPlayers(localId.getAsLong(), List.copyOf(players.values())));
    }

    /** ja692 - 12/12/2026 - Reorder existing rows when the game selects a turn. */
    // ja692 - 12/12/2026 - Use explicit observer status while lobby players mark ready.
    @Override
    public void onHangmanStateUpdated(HangmanPayload state) {
        updateView.accept(() -> {
            spectators = state.getSpectators();
            order = state.getTurnOrder();
            current = state.getCurrentTurnId();
            showPlayers(localId.getAsLong(), java.util.Collections.list(rows.elements()));
        });
    }

    // ja692 - 12/12/2026 - Use server order first and ID order for observers.
    // ja692 - 12/12/2026 - Use explicit observer status while lobby players mark ready.
    public void showPlayers(long clientId, List<User> players) {
        rows.clear();
        if (players.isEmpty()) {
            spectators = java.util.Set.of();
            order = List.of();
            current = Constants.DEFAULT_CLIENT_ID;
        }
        rows.addAll(players.stream().sorted(Comparator.comparingInt((User player) -> {
            int position = order.indexOf(player.getClientId());
            return position < 0 ? Integer.MAX_VALUE : position;
        }).thenComparingLong(User::getClientId)).toList());
        away = false;
        awayButton.setEnabled(false);
        for (User player : players) {
            if (player.getClientId() == clientId) {
                away = player.isAway();
                awayButton.setEnabled(true);
                break;
            }
        }
        awayButton.setText(away ? "Return" : "Mark Away");
    }
}