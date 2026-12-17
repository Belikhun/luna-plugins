package dev.belikhun.luna.modsync.forge.client;

import dev.belikhun.luna.modsync.api.apply.Journal;
import dev.belikhun.luna.modsync.api.client.Hello;
import dev.belikhun.luna.modsync.api.client.PackClient;
import dev.belikhun.luna.modsync.api.client.ReconnectTarget;
import dev.belikhun.luna.modsync.api.crypto.PackKeys;
import dev.belikhun.luna.modsync.api.format.ClientState;
import dev.belikhun.luna.modsync.api.launch.LaunchCommand;
import dev.belikhun.luna.modsync.forge.LunaModsyncForgeMod;
import dev.belikhun.luna.modsync.forge.ModsyncChannel;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Every step of an update the player sees: asking first, downloading, restarting,
 * and what went wrong when something did. The work runs on its own thread; this only
 * reads what it reports.
 */
final class UpdateScreen extends Screen {
	private enum Phase {
		CONSENT,
		WORKING,
		RESTARTING,
		MANUAL_RESTART,
		ERROR,
		REFUSED,
		UNFINISHED
	}

	private static final int RESTART_DELAY_TICKS = 5 * 20;
	private static final int TEXT_WIDTH = 320;

	private final Hello hello;
	private final Screen back;
	private final boolean fromGame;
	private final AtomicBoolean cancelled = new AtomicBoolean();

	private volatile Phase phase;
	private volatile String detail = "";
	private volatile long done;
	private volatile long total;
	private volatile String current = "";
	private volatile boolean checking;
	private int restartTicks = RESTART_DELAY_TICKS;

	/**
	 * @param hello    what the server wants
	 * @param back     where "back" goes; null for the title screen
	 * @param fromGame opened over a running game (warn mode), so it asks before leaving
	 */
	UpdateScreen(Hello hello, Screen back, boolean fromGame) {
		super(Component.literal("Luna Modsync"));
		this.hello = hello;
		this.back = back;
		this.fromGame = fromGame;
		this.phase = initialPhase();
	}

	private UpdateScreen(String failure) {
		super(Component.literal("Luna Modsync"));
		this.hello = null;
		this.back = null;
		this.fromGame = false;
		this.phase = Phase.UNFINISHED;
		this.detail = failure == null
			? ""
			: failure;
	}

	/**
	 * The screen for an update a previous run left half applied.
	 *
	 * @param failure why it stopped, if known
	 * @return the screen
	 */
	static UpdateScreen unfinished(String failure) {
		return new UpdateScreen(failure);
	}

	private Phase initialPhase() {
		PackClient client = ClientSide.client();
		PackClient.Verdict verdict = client.judge(hello);

		switch (verdict) {
			case FOREIGN_PACK -> {
				String theirs = client.state().map(ClientState::name).orElse("khác");

				detail = "Thư mục trò chơi này đang dùng modpack " + theirs + ", còn máy chủ dùng " + hello.name()
					+ ". Hãy cài " + hello.name() + " vào một hồ sơ riêng trong launcher.";

				return Phase.REFUSED;
			}
			case KEY_MISMATCH -> {
				detail = "Khoá ký của modpack trên máy chủ khác với khoá đã lưu khi cài. Có thể máy chủ đã đổi khoá, "
					+ "hoặc có ai đó giả mạo. Hãy hỏi quản trị viên trước khi cập nhật.";

				return Phase.REFUSED;
			}
			case UP_TO_DATE, AHEAD -> {
				// the server saw a stale release; a restart makes the game report the real one
				detail = "Modpack của bạn đã là bản mới nhất, nhưng máy chủ chưa nhận ra. Hãy khởi động lại trò chơi rồi vào lại.";

				return Phase.REFUSED;
			}
			case ADOPT -> {
				return Phase.CONSENT;
			}
			default -> {
				return fromGame
					? Phase.CONSENT
					: Phase.WORKING;
			}
		}
	}

	@Override
	protected void init() {
		clearWidgets();

		int y = height - 52;
		int center = width / 2;

		switch (phase) {
			case CONSENT -> {
				boolean adopting = ClientSide.client().judge(hello) == PackClient.Verdict.ADOPT;

				button(center - 154, y, adopting ? "Cài đặt" : "Cập nhật ngay", this::start);
				button(center + 4, y, adopting ? "Huỷ" : "Để sau", this::leave);
			}
			case WORKING -> button(center - 75, y, "Huỷ", () -> {
				cancelled.set(true);
				leave();
			});
			case RESTARTING -> button(center - 75, y, "Khởi động lại ngay", () -> minecraft.stop());
			case MANUAL_RESTART -> button(center - 75, y, "Thoát trò chơi", () -> minecraft.stop());
			case ERROR -> {
				button(center - 154, y, "Thử lại", this::start);
				button(center + 4, y, "Quay lại", this::leave);
			}
			case REFUSED -> button(center - 75, y, "Quay lại", this::leave);
			case UNFINISHED -> {
				button(center - 154, y, "Khởi động lại", this::resume);
				button(center + 4, y, "Bỏ qua", () -> {
					try {
						ClientSide.client().discard();
					} catch (java.io.IOException e) {
						LunaModsyncForgeMod.LOGGER.warn("cannot discard the unfinished update", e);
					}

					leave();
				});
			}
		}

		if (phase == Phase.WORKING && !checking && total == 0 && done == 0) {
			begin();
		}
	}

	private void button(int x, int y, String label, Runnable action) {
		addRenderableWidget(Button.builder(Component.literal(label), button -> action.run()).bounds(x, y, 150, 20).build());
	}

	private void start() {
		if (minecraft.level != null) {
			// leave the server first: the files are about to change under it
			minecraft.level.disconnect();
			minecraft.clearLevel();
		}

		done = 0;
		total = 0;
		phase = Phase.WORKING;
		minecraft.setScreen(this);
		init();
	}

	private void begin() {
		checking = true;
		cancelled.set(false);
		detail = "";

		Thread worker = new Thread(this::work, "luna-modsync-update");

		worker.setDaemon(true);
		worker.start();
	}

	private void work() {
		PackClient client = ClientSide.client();

		try {
			ClientState base = client.judge(hello) == PackClient.Verdict.ADOPT
				? client.adopt(hello)
				: client.state().orElseThrow();

			// the key matched, so the server may move the pack to another host
			ClientState state = new ClientState(base.format(), base.pack(), hello.name(), base.version(), hello.base(), base.publicKey(), base.hosts(), base.updated());
			PackClient.Prepared prepared = client.prepare(state, hello.version(), hello.hostList(), (bytes, all, path) -> {
				done = bytes;
				total = all;
				current = path;
			}, cancelled);

			if (cancelled.get()) {
				return;
			}

			if (!prepared.plan().needsRestart()) {
				client.commitWithoutRestart(prepared);

				if (ModsyncChannel.refresh(ModsyncChannel.clientVersion(client.state()))) {
					Optional<String> host = firstHost();

					minecraft.execute(() -> {
						if (host.isPresent()) {
							ClientSide.join(host.get());
						} else {
							leave();
						}
					});

					return;
				}
			}

			LaunchCommand launch = LaunchCommand.capture();

			client.handOff(prepared, launch, LunaModsyncForgeMod.jar());
			rememberReconnect();

			if (!launch.canRelaunch()) {
				LunaModsyncForgeMod.LOGGER.info("modsync: cannot relaunch the game: {}", launch.reason());
			}

			phase = launch.canRelaunch()
				? Phase.RESTARTING
				: Phase.MANUAL_RESTART;
		} catch (Exception e) {
			if (cancelled.get()) {
				return;
			}

			LunaModsyncForgeMod.LOGGER.error("modsync update failed", e);
			detail = e.getMessage() == null
				? e.toString()
				: e.getMessage();
			phase = Phase.ERROR;
		} finally {
			checking = false;
		}

		minecraft.execute(this::init);
	}

	private void resume() {
		PackClient client = ClientSide.client();
		Optional<Journal> journal = client.pending();

		if (journal.isEmpty()) {
			leave();

			return;
		}

		try {
			LaunchCommand launch = LaunchCommand.capture();

			client.resume(journal.get(), launch, LunaModsyncForgeMod.jar());
			phase = launch.canRelaunch()
				? Phase.RESTARTING
				: Phase.MANUAL_RESTART;
		} catch (Exception e) {
			LunaModsyncForgeMod.LOGGER.error("modsync cannot resume the update", e);
			detail = e.getMessage() == null ? e.toString() : e.getMessage();
		}

		init();
	}

	private void rememberReconnect() {
		Optional<String> host = firstHost();

		if (host.isEmpty()) {
			return;
		}

		String value = host.get();
		int colon = value.lastIndexOf(':');
		String name = value;
		int port = 25565;

		if (colon > 0 && value.indexOf(':') == colon) {
			try {
				port = Integer.parseInt(value.substring(colon + 1));
				name = value.substring(0, colon);
			} catch (NumberFormatException ignored) {
				// not a port: keep the whole thing as the host
			}
		}

		try {
			ReconnectTarget.of(name, port).write(ClientSide.client().stateDir());
		} catch (java.io.IOException e) {
			LunaModsyncForgeMod.LOGGER.warn("cannot remember the server to rejoin", e);
		}
	}

	private Optional<String> firstHost() {
		return hello == null || hello.hostList().isEmpty()
			? Optional.empty()
			: Optional.of(hello.hostList().get(0));
	}

	private void leave() {
		minecraft.setScreen(back == null ? new TitleScreen() : back);
	}

	@Override
	public void tick() {
		if (phase == Phase.RESTARTING && --restartTicks <= 0) {
			minecraft.stop();
		}
	}

	@Override
	public boolean shouldCloseOnEsc() {
		return phase != Phase.WORKING && phase != Phase.RESTARTING;
	}

	@Override
	public void onClose() {
		leave();
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		renderBackground(graphics);

		int center = width / 2;
		int y = Math.max(20, height / 2 - 70);

		graphics.drawCenteredString(font, Component.literal(heading()).withStyle(ChatFormatting.BOLD), center, y, 0xFFFFFF);
		y += 20;

		for (String paragraph : body()) {
			for (FormattedCharSequence line : font.split(Component.literal(paragraph), TEXT_WIDTH)) {
				graphics.drawString(font, line, center - font.width(line) / 2, y, 0xD0D0D0);
				y += 11;
			}

			y += 5;
		}

		if (phase == Phase.WORKING) {
			drawProgress(graphics, center, y + 4);
		}

		super.render(graphics, mouseX, mouseY, partialTick);
	}

	private void drawProgress(GuiGraphics graphics, int center, int y) {
		int barWidth = 260;
		int left = center - barWidth / 2;
		double fraction = total <= 0
			? 0
			: Math.min(1, done / (double) total);

		graphics.fill(left - 1, y - 1, left + barWidth + 1, y + 9, 0xFF606060);
		graphics.fill(left, y, left + barWidth, y + 8, 0xFF202020);
		graphics.fill(left, y, left + (int) (barWidth * fraction), y + 8, 0xFF55C46A);

		String figures = total <= 0
			? (checking ? "Đang kiểm tra tệp…" : "")
			: size(done) + " / " + size(total);

		graphics.drawCenteredString(font, figures, center, y + 14, 0xA0A0A0);

		if (!current.isEmpty() && total > 0) {
			String shown = current.length() > 60
				? "…" + current.substring(current.length() - 59)
				: current;

			graphics.drawCenteredString(font, shown, center, y + 26, 0x808080);
		}
	}

	private String heading() {
		return switch (phase) {
			case CONSENT -> ClientSide.client().judge(hello) == PackClient.Verdict.ADOPT
				? "Cài modpack " + hello.name()
				: "Có bản cập nhật modpack";
			case WORKING -> "Đang cập nhật " + hello.name();
			case RESTARTING, MANUAL_RESTART -> "Đã tải xong bản cập nhật";
			case ERROR -> "Không cập nhật được";
			case REFUSED -> "Không thể cập nhật";
			case UNFINISHED -> "Bản cập nhật chưa áp dụng xong";
		};
	}

	private List<String> body() {
		List<String> lines = new ArrayList<>();

		switch (phase) {
			case CONSENT -> {
				if (ClientSide.client().judge(hello) == PackClient.Verdict.ADOPT) {
					lines.add("Máy chủ dùng modpack " + hello.name() + ", bản " + hello.version() + ".");
					lines.add("Luna Modsync sẽ tải những tệp còn thiếu hoặc khác với máy chủ vào thư mục trò chơi này, rồi khởi động lại trò chơi. Những mod bạn tự thêm vẫn được giữ nguyên.");
					lines.add("Mã khoá của modpack: " + PackKeys.fingerprint(hello.publicKey()));
				} else {
					int mine = ClientSide.client().state().map(ClientState::version).orElse(0);

					lines.add("Modpack " + hello.name() + " đã có bản " + hello.version() + ", bạn đang ở bản " + mine + ".");
					lines.add("Cập nhật sẽ đưa bạn ra khỏi máy chủ, tải các tệp mới rồi khởi động lại trò chơi và tự vào lại.");
				}
			}
			case WORKING -> lines.add("Bản " + hello.version());
			case RESTARTING -> lines.add("Trò chơi sẽ khởi động lại sau " + Math.max(1, (restartTicks + 19) / 20) + " giây, áp dụng bản cập nhật rồi tự vào lại máy chủ.");
			case MANUAL_RESTART -> lines.add("Launcher của bạn không cho phép tự khởi động lại. Hãy thoát trò chơi rồi mở lại từ launcher: bản cập nhật được áp dụng khi trò chơi đóng, và bạn sẽ tự vào lại máy chủ.");
			case ERROR -> {
				lines.add("Chưa có tệp nào bị thay đổi. Bạn có thể thử lại.");
				lines.add("Chi tiết: " + detail);
			}
			case REFUSED -> lines.add(detail);
			case UNFINISHED -> {
				lines.add("Lần trước trò chơi đóng khi bản cập nhật đang được áp dụng. Khởi động lại để hoàn tất.");

				if (!detail.isEmpty()) {
					lines.add("Chi tiết: " + detail.lines().findFirst().orElse(detail));
				}
			}
		}

		return lines;
	}

	private static String size(long bytes) {
		if (bytes < 1024 * 1024) {
			return Math.max(0, bytes / 1024) + " KB";
		}

		return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
	}
}
