/*
 * This file is part of ChatEx
 * Copyright (C) 2022 ChatEx Team
 * Copyright (C) 2026 MrSpectrumYT
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */
package de.jeter.chatex.utils;

import org.bukkit.entity.Player;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;

public class AntiSpamManager {

    public enum Verdict {
        ALLOWED, COOLDOWN, RATE, REPEAT, GLYPHS
    }

    private static final String ALLOWED_SYMBOLS = ".,!?;:'()[]{}<>-_=*~^|@#%&$№«»…—–";
    private static final long MUTE_WINDOW_MILLIS = 60_000L;

    private static final AntiSpamManager INSTANCE = new AntiSpamManager();

    private final Map<UUID, Long> lastMessageTime = new ConcurrentHashMap<>();
    private final Map<UUID, ConcurrentLinkedDeque<Long>> messageTimes = new ConcurrentHashMap<>();
    private final Map<UUID, String> lastMessage = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> repeatCount = new ConcurrentHashMap<>();
    private final Map<UUID, ConcurrentLinkedDeque<Long>> violations = new ConcurrentHashMap<>();

    private AntiSpamManager() {
    }

    public static AntiSpamManager getInstance() {
        return INSTANCE;
    }

    public Verdict check(Player player, String plain) {
        if (!Config.ANTISPAM_ENABLED.getBoolean() || player.hasPermission("chatex.antispam.bypass")) {
            return Verdict.ALLOWED;
        }

        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        long windowMillis = Config.ANTISPAM_WINDOW_SECONDS.getInt() * 1000L;

        if (Config.ANTISPAM_MAX_IN_WINDOW.getInt() > 0) {
            ConcurrentLinkedDeque<Long> times = messageTimes.computeIfAbsent(id, k -> new ConcurrentLinkedDeque<>());
            times.addLast(now);
            prune(times, now, windowMillis);
            if (times.size() > Config.ANTISPAM_MAX_IN_WINDOW.getInt()) {
                return Verdict.RATE;
            }
        }

        Long last = lastMessageTime.get(id);
        if (last != null && now - last < Config.ANTISPAM_SECONDS.getInt() * 1000L) {
            return Verdict.COOLDOWN;
        }

        if (Config.ANTISPAM_GLYPHS_ENABLE.getBoolean() && isGlyphFlood(plain)) {
            return Verdict.GLYPHS;
        }

        int limit = Config.ANTISPAM_REPEAT_LIMIT.getInt();
        if (limit > 0) {
            String normalized = normalize(plain);
            String previous = lastMessage.get(id);
            int streak = repeatCount.getOrDefault(id, 0);
            if (normalized.equals(previous) && streak + 1 >= limit) {
                return Verdict.REPEAT;
            }
        }

        return Verdict.ALLOWED;
    }

    public void record(Player player, String plain) {
        UUID id = player.getUniqueId();
        lastMessageTime.put(id, System.currentTimeMillis());

        String normalized = normalize(plain);
        if (normalized.equals(lastMessage.get(id))) {
            repeatCount.merge(id, 1, Integer::sum);
        } else {
            lastMessage.put(id, normalized);
            repeatCount.put(id, 1);
        }
    }

    public boolean registerViolation(Player player) {
        int threshold = Config.ANTISPAM_MUTE_AFTER.getInt();
        if (threshold <= 0) {
            return false;
        }

        ConcurrentLinkedDeque<Long> list = violations.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentLinkedDeque<>());
        list.addLast(System.currentTimeMillis());
        prune(list, System.currentTimeMillis(), MUTE_WINDOW_MILLIS);
        return list.size() >= threshold;
    }

    public long getRemainingSeconds(Player player) {
        Long last = lastMessageTime.get(player.getUniqueId());
        if (last == null) {
            return 0;
        }

        long cooldownMillis = Config.ANTISPAM_SECONDS.getInt() * 1000L;
        long remaining = cooldownMillis - (System.currentTimeMillis() - last);
        return remaining > 0 ? TimeUnit.MILLISECONDS.toSeconds(remaining) + 1 : 0;
    }

    public long getRateRemainingSeconds(Player player) {
        ConcurrentLinkedDeque<Long> times = messageTimes.get(player.getUniqueId());
        if (times == null || times.isEmpty()) {
            return 0;
        }

        Long oldest = times.peekFirst();
        if (oldest == null) {
            return 0;
        }

        long windowMillis = Config.ANTISPAM_WINDOW_SECONDS.getInt() * 1000L;
        long remaining = windowMillis - (System.currentTimeMillis() - oldest);
        return remaining > 0 ? TimeUnit.MILLISECONDS.toSeconds(remaining) + 1 : 0;
    }

    private boolean isGlyphFlood(String plain) {
        int minLength = Config.ANTISPAM_GLYPHS_MIN_LENGTH.getInt();
        if (plain.length() < minLength) {
            return false;
        }

        int unusual = 0;
        for (int i = 0; i < plain.length(); i++) {
            char c = plain.charAt(i);
            if (Character.isLetterOrDigit(c) || Character.isWhitespace(c) || ALLOWED_SYMBOLS.indexOf(c) >= 0) {
                continue;
            }
            unusual++;
        }

        return (double) unusual / plain.length() >= Config.ANTISPAM_GLYPHS_RATIO.getDouble();
    }

    private String normalize(String plain) {
        return plain.toLowerCase(Locale.ROOT).trim();
    }

    private void prune(ConcurrentLinkedDeque<Long> deque, long now, long windowMillis) {
        Iterator<Long> it = deque.iterator();
        while (it.hasNext()) {
            Long t = it.next();
            if (now - t > windowMillis) {
                it.remove();
            } else {
                return;
            }
        }
    }

    public void remove(Player player) {
        UUID id = player.getUniqueId();
        lastMessageTime.remove(id);
        messageTimes.remove(id);
        lastMessage.remove(id);
        repeatCount.remove(id);
        violations.remove(id);
    }

    public void clear() {
        lastMessageTime.clear();
        messageTimes.clear();
        lastMessage.clear();
        repeatCount.clear();
        violations.clear();
    }
}
