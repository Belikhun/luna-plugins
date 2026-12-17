package dev.belikhun.luna.curfew;

import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import org.slf4j.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * A bedtime for a chosen set of accounts (one person's), enforced by the proxy.
 *
 * Each night at {@code bedtime} Mèo Béo tells them to wrap up, reminds them
 * through {@code grace-minutes}, then disconnects them with a good night and
 * refuses every login until {@code wake}. Every line comes from the message
 * store in curfew.yml, drawn without replacement per kind of message so the
 * same words do not come back until the whole pool has been used: each night
 * reads differently. The file is read again whenever it changes.
 */
public final class Curfew {
	private static final MiniMessage MINI = MiniMessage.miniMessage();

	private final Object plugin;
	private final ProxyServer proxy;
	private final Logger logger;
	private final Path file;

	private volatile Settings settings = Settings.disabled();
	private long loadedModified = Long.MIN_VALUE;
	private ScheduledTask task;

	/** Reminder slots already sent per account, keyed "night|minute". */
	private final Map<UUID, Set<String>> sent = new ConcurrentHashMap<>();
	/** Refused logins per night, so each refusal reads differently. */
	private final Map<LocalDate, Integer> refusals = new ConcurrentHashMap<>();
	/** Last time any of the accounts was seen online. */
	private volatile Instant lastOnline = Instant.EPOCH;

	public Curfew(Object plugin, ProxyServer proxy, Logger logger, Path dataDirectory) {
		this.plugin = plugin;
		this.proxy = proxy;
		this.logger = logger;
		this.file = dataDirectory.resolve("curfew.yml");
	}

	public void start() {
		ensureDefault();
		reloadIfChanged();
		task = proxy.getScheduler().buildTask(plugin, this::tick).delay(5, TimeUnit.SECONDS).repeat(5, TimeUnit.SECONDS).schedule();
	}

	public void shutdown() {
		if (task != null) {
			task.cancel();
		}
	}

	// ------------------------------------------------------------------ events

	@Subscribe(order = PostOrder.FIRST)
	public void onPreLogin(PreLoginEvent event) {
		if (!event.getResult().isAllowed()) {
			return;
		}

		Component refusal = refusalFor(event.getUsername(), null);

		if (refusal != null) {
			event.setResult(PreLoginEvent.PreLoginComponentResult.denied(refusal));
		}
	}

	@Subscribe(order = PostOrder.FIRST)
	public void onLogin(LoginEvent event) {
		if (!event.getResult().isAllowed()) {
			return;
		}

		Player player = event.getPlayer();
		Component refusal = refusalFor(player.getUsername(), player.getUniqueId());

		if (refusal != null) {
			event.setResult(ResultedEvent.ComponentResult.denied(refusal));
		}
	}

	@Subscribe
	public void onPostLogin(PostLoginEvent event) {
		Player player = event.getPlayer();
		Settings s = settings;

		if (!s.enabled || !s.matches(player.getUsername(), player.getUniqueId())) {
			return;
		}

		Night night = s.night(Instant.now());

		if (night == null || night.minutes >= s.graceMinutes) {
			return;
		}

		// Back inside the grace period (a dropped connection): every reminder
		// already due counts as sent, and one line says how long is left.
		Set<String> done = sent.computeIfAbsent(player.getUniqueId(), k -> ConcurrentHashMap.newKeySet());
		for (Reminder r : s.reminders) {
			if (r.at <= night.minutes) {
				done.add(night.date + "|" + r.at);
			}
		}

		int left = Math.max(1, s.graceMinutes - (int) night.minutes);
		if (night.minutes >= 1) {
			proxy.getScheduler().buildTask(plugin, () -> sendLines(player, s, "grace-rejoin", night.date, left))
				.delay(4, TimeUnit.SECONDS).schedule();
		} else {
			done.remove(night.date + "|0");
		}
	}

	// ------------------------------------------------------------------ logic

	private Component refusalFor(String username, UUID uuid) {
		Settings s = settings;

		if (!s.enabled || !s.matches(username, uuid)) {
			return null;
		}

		Instant now = Instant.now();
		Night night = s.night(now);

		if (night == null) {
			return null;
		}

		if (night.minutes < s.graceMinutes) {
			// Inside the grace period only someone who was already playing comes back.
			Instant bedtime = night.bedtimeInstant(s);
			if (lastOnline.isAfter(bedtime.minus(Duration.ofMinutes(30)))) {
				return null;
			}

			logger.info("Từ chối " + username + ": đã quá giờ ngủ (chưa chơi tối nay).");
			return screen(s, pick(s, "late", night.date, nextRefusal(night.date), 0));
		}

		logger.info("Từ chối " + username + ": đang trong giờ ngủ.");
		return screen(s, pick(s, "denied", night.date, nextRefusal(night.date), 0));
	}

	private int nextRefusal(LocalDate date) {
		return refusals.merge(date, 1, Integer::sum) - 1;
	}

	private void tick() {
		try {
			reloadIfChanged();
			Settings s = settings;

			if (!s.enabled) {
				return;
			}

			Instant now = Instant.now();
			Night night = s.night(now);
			List<Player> targets = new ArrayList<>();

			for (Player player : proxy.getAllPlayers()) {
				if (s.matches(player.getUsername(), player.getUniqueId())) {
					targets.add(player);
				}
			}

			if (!targets.isEmpty()) {
				lastOnline = now;
			}

			if (night == null) {
				return;
			}

			double elapsedSeconds = night.seconds;

			for (Player player : targets) {
				if (elapsedSeconds >= s.graceMinutes * 60.0) {
					List<String> lines = pick(s, "goodnight", night.date, 0, 0);
					player.disconnect(screen(s, lines));
					logger.info("Đã chúc ngủ ngon và ngắt kết nối " + player.getUsername() + ".");
					continue;
				}

				Set<String> done = sent.computeIfAbsent(player.getUniqueId(), k -> ConcurrentHashMap.newKeySet());
				Reminder due = null;

				for (Reminder r : s.reminders) {
					String key = night.date + "|" + r.at;
					if (done.contains(key)) {
						continue;
					}

					double at = r.at * 60.0 + jitter(s, night.date, r);
					if (elapsedSeconds >= at) {
						done.add(key);
						due = r; // only the latest one due is sent
					}
				}

				if (due != null) {
					int left = Math.max(1, s.graceMinutes - due.at);
					sendLines(player, s, due.pool, night.date, left);
					logger.info("Đã nhắc " + player.getUsername() + " (" + due.pool + ", còn " + left + " phút).");
				}
			}

			// Forget slots of older nights.
			String prefix = night.date + "|";
			for (Set<String> done : sent.values()) {
				done.removeIf(k -> !k.startsWith(prefix));
			}
			refusals.keySet().removeIf(d -> d.isBefore(night.date.minusDays(1)));
		} catch (Throwable t) {
			logger.warn("Lỗi khi chạy giờ ngủ: " + t);
		}
	}

	private double jitter(Settings s, LocalDate date, Reminder r) {
		if (s.jitterSeconds <= 0) {
			return 0;
		}

		// Never push a reminder past the one after it, nor past the kick.
		int room = (s.graceMinutes - r.at) * 60 - 20;
		for (Reminder other : s.reminders) {
			if (other.at > r.at) {
				room = Math.min(room, (other.at - r.at) * 60 - 20);
			}
		}

		int max = Math.max(0, Math.min(s.jitterSeconds, room));
		Random random = new Random(date.toEpochDay() * 7919L + r.at * 104729L);
		return max == 0 ? 0 : random.nextInt(max + 1);
	}

	private void sendLines(Player player, Settings s, String pool, LocalDate date, int minutesLeft) {
		List<String> lines = pick(s, pool, date, 0, minutesLeft);
		long delay = 0;
		Random random = new Random();

		for (String line : lines) {
			Component message = MINI.deserialize(s.dmFormat.replace("{message}", line));
			if (delay == 0) {
				player.sendMessage(message);
			} else {
				proxy.getScheduler().buildTask(plugin, () -> {
					if (player.isActive()) {
						player.sendMessage(message);
					}
				}).delay(delay, TimeUnit.MILLISECONDS).schedule();
			}
			delay += 1500 + random.nextInt(2500) + line.length() * 25L;
		}
	}

	private Component screen(Settings s, List<String> lines) {
		return MINI.deserialize(s.screenFormat.replace("{message}", String.join("\n", lines)));
	}

	/**
	 * The message for one slot: a shuffle bag over the pool, so a pool of n
	 * messages shows every one of them once in n nights (or n refusals) before
	 * any repeats, and never the same one twice in a row.
	 */
	private List<String> pick(Settings s, String pool, LocalDate date, int attempt, int minutesLeft) {
		List<List<String>> entries = s.messages.getOrDefault(pool, List.of());

		if (entries.isEmpty()) {
			return List.of("Tới giờ đi ngủ rồi nha.");
		}

		int n = entries.size();
		long position = pool.equals("denied") || pool.equals("late")
			? date.toEpochDay() * n + attempt
			: date.toEpochDay();
		long cycle = Math.floorDiv(position, n);
		int index = (int) Math.floorMod(position, n);
		int[] order = bag(pool, cycle, n);

		if (n > 1 && index == 0) {
			int[] previous = bag(pool, cycle - 1, n);
			if (order[0] == previous[n - 1]) {
				int t = order[0];
				order[0] = order[1];
				order[1] = t;
			}
		}

		List<String> chosen = entries.get(order[index]);
		Random random = new Random(position * 31L + pool.hashCode());
		String name = s.names.isEmpty() ? "bạn" : s.names.get(random.nextInt(s.names.size()));
		List<String> out = new ArrayList<>(chosen.size());

		for (String line : chosen) {
			out.add(line
				.replace("{name}", name)
				.replace("{minutes}", String.valueOf(minutesLeft))
				.replace("{wake}", s.wakeText));
		}

		return out;
	}

	private static int[] bag(String pool, long cycle, int n) {
		List<Integer> order = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			order.add(i);
		}
		Collections.shuffle(order, new Random(cycle * 0x9E3779B97F4A7C15L ^ pool.hashCode()));
		int[] out = new int[n];
		for (int i = 0; i < n; i++) {
			out[i] = order.get(i);
		}
		return out;
	}

	// ------------------------------------------------------------------ config

	private void ensureDefault() {
		try {
			if (Files.exists(file)) {
				return;
			}
			Files.createDirectories(file.getParent());
			try (InputStream in = Curfew.class.getClassLoader().getResourceAsStream("curfew.yml")) {
				if (in != null) {
					Files.copy(in, file);
				}
			}
		} catch (Exception e) {
			logger.warn("Không tạo được curfew.yml: " + e.getMessage());
		}
	}

	private void reloadIfChanged() {
		try {
			if (!Files.exists(file)) {
				if (settings.enabled) {
					settings = Settings.disabled();
				}
				return;
			}

			long modified = Files.getLastModifiedTime(file).toMillis();
			if (modified == loadedModified) {
				return;
			}

			loadedModified = modified;
			Map<String, Object> root;
			try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				Object raw = new Yaml().load(reader);
				root = raw instanceof Map<?, ?> m ? castMap(m) : Map.of();
			}

			settings = Settings.parse(root);
			Settings s = settings;
			logger.info("Đã nạp curfew.yml: " + (s.enabled ? "bật" : "tắt") + ", " + s.bedtime + " + " + s.graceMinutes
				+ " phút, mở lại " + s.wakeText + ", " + s.accountCount() + " tài khoản, "
				+ s.messages.values().stream().mapToInt(List::size).sum() + " tin nhắn.");
		} catch (Exception e) {
			logger.warn("Không đọc được curfew.yml, giữ cấu hình cũ: " + e.getMessage());
		}
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> castMap(Map<?, ?> map) {
		return (Map<String, Object>) map;
	}

	private record Reminder(int at, String pool) {
	}

	/** Where now falls in tonight's curfew: the evening's date and the time since bedtime. */
	private record Night(LocalDate date, double seconds, double minutes, ZoneId zone, LocalTime bedtime) {
		Instant bedtimeInstant(Settings s) {
			return ZonedDateTime.of(date, bedtime, zone).toInstant();
		}
	}

	private static final class Settings {
		boolean enabled;
		ZoneId zone = ZoneId.of("Asia/Ho_Chi_Minh");
		LocalTime bedtime = LocalTime.of(22, 0);
		LocalTime wake = LocalTime.of(6, 0);
		String wakeText = "6 giờ";
		int graceMinutes = 15;
		int jitterSeconds = 40;
		Set<LocalDate> skip = new HashSet<>();
		Set<String> names0 = new HashSet<>();
		Set<UUID> uuids = new HashSet<>();
		List<String> names = new ArrayList<>();
		List<Reminder> reminders = new ArrayList<>();
		Map<String, List<List<String>>> messages = new HashMap<>();
		String dmFormat = "<white>{message}</white>";
		String screenFormat = "<white>{message}</white>";

		static Settings disabled() {
			return new Settings();
		}

		int accountCount() {
			return names0.size() + uuids.size();
		}

		boolean matches(String username, UUID uuid) {
			return (username != null && names0.contains(username.toLowerCase(Locale.ROOT)))
				|| (uuid != null && uuids.contains(uuid));
		}

		/** Null outside the curfew (and on skipped evenings). */
		Night night(Instant now) {
			ZonedDateTime local = now.atZone(zone);
			long sinceBed = Duration.between(local.toLocalTime(), bedtime).negated().getSeconds();
			long day = 24 * 3600;
			sinceBed = Math.floorMod(sinceBed, day);
			long length = Math.floorMod(Duration.between(bedtime, wake).getSeconds(), day);

			if (sinceBed >= length) {
				return null;
			}

			LocalDate evening = local.minusSeconds(sinceBed).toLocalDate();
			if (skip.contains(evening)) {
				return null;
			}

			return new Night(evening, sinceBed, sinceBed / 60.0, zone, bedtime);
		}

		static Settings parse(Map<String, Object> root) {
			Settings s = new Settings();
			s.enabled = Boolean.TRUE.equals(root.get("enabled"));
			if (root.get("timezone") != null) {
				s.zone = ZoneId.of(String.valueOf(root.get("timezone")));
			}
			if (root.get("bedtime") != null) {
				s.bedtime = LocalTime.parse(String.valueOf(root.get("bedtime")));
			}
			if (root.get("wake") != null) {
				s.wake = LocalTime.parse(String.valueOf(root.get("wake")));
			}
			s.wakeText = s.wake.getMinute() == 0 ? s.wake.getHour() + " giờ" : s.wake.getHour() + " giờ " + s.wake.getMinute();
			if (root.get("grace-minutes") instanceof Number n) {
				s.graceMinutes = Math.max(1, n.intValue());
			}
			if (root.get("jitter-seconds") instanceof Number n) {
				s.jitterSeconds = Math.max(0, n.intValue());
			}
			if (root.get("skip-dates") instanceof List<?> list) {
				for (Object o : list) {
					s.skip.add(LocalDate.parse(String.valueOf(o)));
				}
			}
			if (root.get("accounts") instanceof List<?> list) {
				for (Object o : list) {
					String v = String.valueOf(o).trim();
					try {
						s.uuids.add(UUID.fromString(v));
					} catch (IllegalArgumentException notUuid) {
						s.names0.add(v.toLowerCase(Locale.ROOT));
					}
				}
			}
			if (root.get("names") instanceof List<?> list) {
				for (Object o : list) {
					s.names.add(String.valueOf(o));
				}
			}
			if (root.get("reminders") instanceof List<?> list) {
				for (Object o : list) {
					if (o instanceof Map<?, ?> m && m.get("at") instanceof Number at && m.get("pool") != null) {
						s.reminders.add(new Reminder(at.intValue(), String.valueOf(m.get("pool"))));
					}
				}
			}
			s.reminders.sort((a, b) -> Integer.compare(a.at, b.at));
			if (root.get("format") instanceof Map<?, ?> f) {
				if (f.get("dm") != null) {
					s.dmFormat = String.valueOf(f.get("dm"));
				}
				if (f.get("screen") != null) {
					s.screenFormat = String.valueOf(f.get("screen"));
				}
			}
			if (root.get("messages") instanceof Map<?, ?> m) {
				for (Map.Entry<?, ?> e : m.entrySet()) {
					List<List<String>> pool = new ArrayList<>();
					if (e.getValue() instanceof List<?> list) {
						for (Object item : list) {
							if (item instanceof List<?> lines) {
								List<String> l = new ArrayList<>();
								for (Object line : lines) {
									l.add(String.valueOf(line));
								}
								if (!l.isEmpty()) {
									pool.add(l);
								}
							} else if (item != null) {
								pool.add(List.of(String.valueOf(item)));
							}
						}
					}
					s.messages.put(String.valueOf(e.getKey()), pool);
				}
			}
			return s;
		}
	}
}
