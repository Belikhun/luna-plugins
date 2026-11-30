package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.core.mc.ui.LunaChestMenuBase;
import dev.belikhun.luna.core.mc.ui.LunaItems;
import dev.belikhun.luna.core.mc.ui.LunaMenuHost;
import dev.belikhun.luna.music.api.model.Requester;
import dev.belikhun.luna.music.api.model.Track;
import dev.belikhun.luna.music.api.model.TrackRequest;
import dev.belikhun.luna.music.api.session.SessionKey;
import dev.belikhun.luna.music.api.session.SessionSnapshot;
import dev.belikhun.luna.music.api.store.PlayerTracks;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /music} with no arguments: the player's own session on one screen.
 *
 * Top row: the session, like, what plays, autoplay, the listen toggle. Four
 * rows of the queue as records, right-click to take your own out. Bottom row:
 * paging, favorites, add, library, skip, history, and for admins pause and
 * stop. It redraws itself once a second while open, so the elapsed time and
 * the queue stay true.
 *
 * Favorites and history open a second screen of their own: five rows of
 * records, left-click to queue one again, right-click to unlike a favorite or
 * like something from the history.
 */
public final class MusicMenu {
	private static final int ROWS = 6;
	private static final int QUEUE_FIRST = 9;
	private static final int QUEUE_SLOTS = 36;

	private static final List<String> DISCS = List.of(
		"music_disc_cat",
		"music_disc_blocks",
		"music_disc_chirp",
		"music_disc_far",
		"music_disc_mall",
		"music_disc_mellohi",
		"music_disc_stal",
		"music_disc_strad",
		"music_disc_ward",
		"music_disc_wait",
		"music_disc_otherside",
		"music_disc_pigstep",
		"music_disc_13",
		"music_disc_relic"
	);

	private static final String FILLER = "gray_stained_glass_pane";

	private final MusicRuntime runtime;
	private static final int LIST_SLOTS = 45;

	private final LunaMenuHost host = new LunaMenuHost(ROWS);
	private final LunaMenuHost lists = new LunaMenuHost(ROWS);
	private final Map<UUID, Integer> pages = new ConcurrentHashMap<>();
	private final Map<UUID, Integer> listPages = new ConcurrentHashMap<>();

	MusicMenu(MusicRuntime runtime) {
		this.runtime = runtime;
	}

	private MusicMessages messages() {
		return runtime.messages();
	}

	public void open(ServerPlayer player) {
		pages.putIfAbsent(player.getUUID(), 0);
		SessionKey key = runtime.engine().contextOf(player.getUUID());
		String title = messages().mini("menu.title", MusicMessages.Args.of().mini("session", plainLabel(key)));
		host.open(player, messages().render(title), menu -> render(player, menu));
	}

	/** Redraw every open menu; the runtime calls this once a second. */
	void refresh() {
		for (ServerPlayer player : runtime.server().getPlayerList().getPlayers()) {
			if (host.isOpen(player.getUUID())) {
				host.redraw(player, menu -> render(player, menu));
			}
		}
	}

	void forget(UUID player) {
		host.forget(player);
		lists.forget(player);
		pages.remove(player);
		listPages.remove(player);
	}

	void closeAll() {
		host.closeAll();
		lists.closeAll();
	}

	private void render(ServerPlayer player, LunaChestMenuBase menu) {
		menu.clearTopSlots();

		SessionKey key = runtime.engine().contextOf(player.getUUID());
		SessionSnapshot snapshot = runtime.engine().snapshot(key).orElse(null);
		Requester viewer = runtime.requester(player);
		List<TrackRequest> queue = snapshot == null ? List.of() : snapshot.queue();
		int pageCount = Math.max(1, (queue.size() + QUEUE_SLOTS - 1) / QUEUE_SLOTS);
		int page = Math.min(pages.getOrDefault(player.getUUID(), 0), pageCount - 1);
		pages.put(player.getUUID(), page);

		for (int slot = 0; slot < 9; slot++) {
			menu.setDecoration(slot, filler());
			menu.setDecoration(45 + slot, filler());
		}

		menu.setDecoration(0, sessionItem(key, snapshot));
		menu.setDecoration(4, nowPlayingItem(snapshot));
		menu.setTopSlot(2, likeItem(player), () -> toggleLike(player));

		if (runtime.engine().config().autoplayEnabled()) {
			boolean mayToggle = runtime.actions().mayToggleAutoplay(player.createCommandSourceStack(), key);
			menu.setTopSlot(6, autoplayItem(key, mayToggle), () -> {
				if (!mayToggle) {
					return;
				}

				runtime.engine().setAutoplay(key, !runtime.engine().autoplay(key))
					.whenComplete((changed, error) -> runtime.server().execute(() -> host.redraw(player, next -> render(player, next))));
			});
		}
		menu.setTopSlot(8, listenItem(player), () -> {
			boolean listening = runtime.engine().listening(player.getUUID());
			runtime.actions().listen(player.createCommandSourceStack(), !listening);
			host.redraw(player, next -> render(player, next));
		});

		for (int index = 0; index < QUEUE_SLOTS; index++) {
			int position = page * QUEUE_SLOTS + index;

			if (position >= queue.size()) {
				break;
			}

			TrackRequest request = queue.get(position);
			boolean removable = viewer.admin() || request.requestedBy(viewer);
			int shownPosition = position + 1;

			menu.setTopSlot(QUEUE_FIRST + index, entryItem(request, shownPosition, removable), click -> {
				if (!removable || !click.isRight()) {
					return;
				}

				runtime.actions().remove(player.createCommandSourceStack(), shownPosition);
			});
		}

		if (page > 0) {
			menu.setTopSlot(45, LunaItems.of("arrow", messages().mini("menu.previous", null), List.of()), () -> {
				pages.put(player.getUUID(), page - 1);
				host.redraw(player, next -> render(player, next));
			});
		}

		int favoriteCount = runtime.engine().favorites(player.getUUID()).size();
		int historyCount = runtime.engine().history(player.getUUID()).size();
		menu.setTopSlot(46, LunaItems.of("pink_dye", messages().mini("menu.favorites", null), messages().miniLines("menu.favorites-lore", MusicMessages.Args.of("count", favoriteCount))), () -> openList(player, true));
		menu.setTopSlot(52, LunaItems.of("book", messages().mini("menu.history", null), messages().miniLines("menu.history-lore", MusicMessages.Args.of("count", historyCount))), () -> openList(player, false));
		menu.setTopSlot(47, LunaItems.of("writable_book", messages().mini("menu.add", null), messages().miniLines("menu.add-lore", null)), () -> beginAdd(player));
		menu.setTopSlot(48, LunaItems.of("bookshelf", messages().mini("menu.library", null), messages().miniLines("menu.library-lore", null)), () -> {
			player.closeContainer();
			runtime.actions().library(player.createCommandSourceStack());
		});

		MusicMessages.Args voteArgs = MusicMessages.Args.of()
			.text("votes", snapshot == null ? 0 : snapshot.votes())
			.text("required", snapshot == null ? 1 : snapshot.votesRequired());
		menu.setTopSlot(49, LunaItems.of("feather", messages().mini("menu.skip", null), messages().miniLines("menu.skip-lore", voteArgs)), () ->
			runtime.actions().skip(player.createCommandSourceStack()));

		if (viewer.admin() && snapshot != null && snapshot.active()) {
			boolean paused = snapshot.state() == SessionSnapshot.State.PAUSED;
			menu.setTopSlot(50, LunaItems.of("clock", messages().mini(paused ? "menu.resume" : "menu.pause", null), List.of()), () ->
				runtime.actions().pause(player.createCommandSourceStack(), !paused));
			menu.setTopSlot(51, LunaItems.of("barrier", messages().mini("menu.stop", null), List.of()), () ->
				runtime.actions().stop(player.createCommandSourceStack()));
		}

		if (page < pageCount - 1) {
			menu.setTopSlot(53, LunaItems.of("arrow", messages().mini("menu.next", null), List.of()), () -> {
				pages.put(player.getUUID(), page + 1);
				host.redraw(player, next -> render(player, next));
			});
		}
	}

	private void toggleLike(ServerPlayer player) {
		Track playing = runtime.engine().playingFor(player.getUUID());

		if (playing == null) {
			return;
		}

		boolean liked = runtime.engine().liked(player.getUUID(), playing.key());
		runtime.engine().like(player.getUUID(), !liked)
			.whenComplete((result, error) -> runtime.server().execute(() -> host.redraw(player, next -> render(player, next))));
	}

	private ItemStack likeItem(ServerPlayer player) {
		Track playing = runtime.engine().playingFor(player.getUUID());

		if (playing == null) {
			return LunaItems.of("gray_dye", messages().mini("menu.like-nothing", null), List.of());
		}

		if (runtime.engine().liked(player.getUUID(), playing.key())) {
			return LunaItems.of("pink_dye", messages().mini("menu.liked", null), messages().miniLines("menu.liked-lore", null), true);
		}

		return LunaItems.of("pink_dye", messages().mini("menu.like", null), messages().miniLines("menu.like-lore", null));
	}

	private ItemStack autoplayItem(SessionKey key, boolean mayToggle) {
		boolean on = runtime.engine().autoplay(key);
		String prefix = on ? "menu.autoplay-on" : "menu.autoplay-off";
		List<String> lore = new ArrayList<>(messages().miniLines(prefix + "-lore", null));

		if (!mayToggle) {
			lore.add(messages().mini("menu.autoplay-locked", null));
		}

		return LunaItems.of(on ? "repeater" : "comparator", messages().mini(prefix, null), lore);
	}

	// ----- favorites and history -----

	/** Open a player's favorites ({@code favorites}) or history on its first page. */
	public void openList(ServerPlayer player, boolean favorites) {
		listPages.put(player.getUUID(), 0);
		int count = entries(player, favorites).size();
		String title = messages().mini(favorites ? "menu.favorites-title" : "menu.history-title", MusicMessages.Args.of("count", count));
		lists.open(player, messages().render(title), menu -> renderList(player, menu, favorites));
	}

	private List<PlayerTracks.Entry> entries(ServerPlayer player, boolean favorites) {
		return favorites
			? runtime.engine().favorites(player.getUUID())
			: runtime.engine().history(player.getUUID());
	}

	private void renderList(ServerPlayer player, LunaChestMenuBase menu, boolean favorites) {
		menu.clearTopSlots();

		List<PlayerTracks.Entry> entries = entries(player, favorites);
		int pageCount = Math.max(1, (entries.size() + LIST_SLOTS - 1) / LIST_SLOTS);
		int page = Math.min(listPages.getOrDefault(player.getUUID(), 0), pageCount - 1);
		listPages.put(player.getUUID(), page);

		for (int slot = 45; slot < 54; slot++) {
			menu.setDecoration(slot, filler());
		}

		if (entries.isEmpty()) {
			String prefix = favorites ? "menu.favorites-empty" : "menu.history-empty";
			List<String> lore = favorites ? messages().miniLines(prefix + "-lore", null) : List.of();
			menu.setDecoration(22, LunaItems.of("barrier", messages().mini(prefix, null), lore));
		}

		for (int index = 0; index < LIST_SLOTS; index++) {
			int position = page * LIST_SLOTS + index;

			if (position >= entries.size()) {
				break;
			}

			Track track = entries.get(position).track();
			String target = PlayerTracks.idOf(track.key());
			menu.setTopSlot(index, listItem(player, entries.get(position), favorites), click -> {
				if (!click.isRight()) {
					runtime.actions().playEntry(player.createCommandSourceStack(), favorites, target);
					return;
				}

				if (favorites) {
					runtime.engine().unfavorite(player.getUUID(), track.key());
				} else {
					runtime.engine().like(player.getUUID(), track);
				}

				lists.redraw(player, next -> renderList(player, next, favorites));
			});
		}

		if (page > 0) {
			menu.setTopSlot(45, LunaItems.of("arrow", messages().mini("menu.previous", null), List.of()), () -> {
				listPages.put(player.getUUID(), page - 1);
				lists.redraw(player, next -> renderList(player, next, favorites));
			});
		}

		menu.setTopSlot(49, LunaItems.of("oak_door", messages().mini("menu.back", null), List.of()), () -> open(player));

		if (page < pageCount - 1) {
			menu.setTopSlot(53, LunaItems.of("arrow", messages().mini("menu.next", null), List.of()), () -> {
				listPages.put(player.getUUID(), page + 1);
				lists.redraw(player, next -> renderList(player, next, favorites));
			});
		}
	}

	private ItemStack listItem(ServerPlayer player, PlayerTracks.Entry entry, boolean favorites) {
		Track track = entry.track();
		MusicMessages.Args args = MusicMessages.Args.of()
			.text("title", MusicActions.shorten(track.title(), 50))
			.text("uploader", track.uploader().isBlank() ? "?" : track.uploader())
			.text("duration", MusicFormat.duration(track))
			.text("ago", runtime.actions().ago(entry.at()));
		String disc = DISCS.get(Math.floorMod(track.key().hashCode(), DISCS.size()));

		if (favorites) {
			return LunaItems.of(disc, messages().mini("menu.favorite", args), messages().miniLines("menu.favorite-lore", args));
		}

		boolean liked = runtime.engine().liked(player.getUUID(), track.key());
		List<String> lore = new ArrayList<>(messages().miniLines("menu.history-entry-lore", args));

		if (liked) {
			lore.add(messages().mini("menu.history-entry-liked", null));
		}

		return LunaItems.of(disc, messages().mini("menu.favorite", args), lore, liked);
	}

	private void beginAdd(ServerPlayer player) {
		player.closeContainer();

		if (runtime.prompts() == null) {
			player.sendSystemMessage(messages().chat("menu.add-prompt", null));
			return;
		}

		player.sendSystemMessage(messages().chat("menu.add-prompt", null));
		runtime.prompts().await(player, input -> {
			String trimmed = input.strip();

			if (trimmed.isEmpty() || isCancelWord(trimmed)) {
				open(player);
				return;
			}

			CommandSourceStack source = player.createCommandSourceStack();
			runtime.actions().play(source, trimmed, false);
		});
	}

	private static boolean isCancelWord(String input) {
		String lower = input.toLowerCase(Locale.ROOT);
		return lower.equals("huy") || lower.equals("hủy") || lower.equals("huỷ") || lower.equals("cancel");
	}

	private String plainLabel(SessionKey key) {
		// a container title renders MiniMessage, but keep it short: the screen is narrow
		return runtime.sessionLabel(key);
	}

	private ItemStack filler() {
		return LunaItems.of(FILLER, " ", List.of());
	}

	private ItemStack sessionItem(SessionKey key, SessionSnapshot snapshot) {
		long total = 0;
		int count = 0;
		int listeners = 0;

		if (snapshot != null) {
			for (TrackRequest request : snapshot.queue()) {
				total += request.track().durationSeconds();
			}

			count = snapshot.queue().size();
			listeners = snapshot.listeners().size();
		}

		MusicMessages.Args args = MusicMessages.Args.of()
			.mini("session", runtime.sessionLabel(key))
			.text("listeners", listeners)
			.text("count", count)
			.text("total", MusicFormat.words(total));
		return LunaItems.of("note_block", messages().mini("menu.session", args), messages().miniLines("menu.session-lore", args));
	}

	private ItemStack nowPlayingItem(SessionSnapshot snapshot) {
		if (snapshot == null || snapshot.current() == null) {
			return LunaItems.of("jukebox", messages().mini("menu.nothing", null), List.of());
		}

		TrackRequest current = snapshot.current();
		Track track = current.track();
		MusicMessages.Args args = MusicMessages.Args.of()
			.text("title", MusicActions.shorten(track.title(), 50))
			.text("uploader", track.uploader().isBlank() ? "?" : track.uploader())
			.mini("time", runtime.timeMini(snapshot.elapsedSeconds(), track))
			.text("requester", current.requester().name());
		return LunaItems.of("jukebox", messages().mini("menu.now-playing", args), messages().miniLines("menu.now-playing-lore", args), true);
	}

	private ItemStack listenItem(ServerPlayer player) {
		boolean listening = runtime.engine().listening(player.getUUID());
		String material = listening ? "lime_dye" : "gray_dye";
		String prefix = listening ? "menu.listen-on" : "menu.listen-off";
		return LunaItems.of(material, messages().mini(prefix, null), messages().miniLines(prefix + "-lore", null));
	}

	private ItemStack entryItem(TrackRequest request, int position, boolean removable) {
		MusicMessages.Args args = MusicMessages.Args.of()
			.text("title", MusicActions.shorten(request.track().title(), 50))
			.text("position", position)
			.text("duration", MusicFormat.duration(request.track()))
			.text("requester", request.requester().name());
		List<String> lore = new ArrayList<>(messages().miniLines("menu.entry-lore", args));

		if (removable) {
			lore.add(messages().mini("menu.entry-remove", null));
		}

		String disc = DISCS.get(Math.floorMod(request.track().key().hashCode(), DISCS.size()));
		return LunaItems.of(disc, messages().mini("menu.entry", args), lore);
	}
}
