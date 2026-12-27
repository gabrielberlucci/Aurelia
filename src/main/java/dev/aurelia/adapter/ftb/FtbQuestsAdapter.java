package dev.aurelia.adapter.ftb;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.ChapterGroup;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.QuestObjectBase;
import dev.ftb.mods.ftbquests.quest.ServerQuestFile;
import dev.ftb.mods.ftbquests.quest.TeamData;
import dev.ftb.mods.ftbquests.quest.reward.Reward;
import dev.ftb.mods.ftbquests.quest.task.Task;
import net.minecraft.core.HolderLookup;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Optional FTB Quests adapter loaded strictly when {@code ModList.get().isLoaded("ftbquests")}.
 * Exposes chapter listing, quest/task progress reading, reward claiming, and compact opportunity
 * summaries backed by {@link ServerQuestFile} and the companion's FTB {@link TeamData}.
 */
public final class FtbQuestsAdapter implements MuseModAdapter, MuseModAdapter.QuestAccessProvider {

    public static final String ADAPTER_ID = "ftbquests";
    public static final String TARGET_MOD_ID = "ftbquests";
    public static final int DEFAULT_LIMIT = 30;
    public static final int MAX_LIMIT = 100;

    @Override
    public String id() {
        return ADAPTER_ID;
    }

    @Override
    public String modId() {
        return TARGET_MOD_ID;
    }

    @Override
    public List<String> capabilities() {
        return List.of("quest_chapters", "quest_progress", "quest_claim", "quest_opportunity_summary");
    }

    @Override
    public AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        if (companion == null) {
            return AdapterRegistry.CallResult.failure("companion_offline", "Companion must be online.", id(), action);
        }
        String normalized = action.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "list_chapters" -> {
                boolean includeQuests = boolParam(params, "include_quests", false);
                String group = stringParam(params, "group");
                int limit = clampLimit(intParam(params, "limit", DEFAULT_LIMIT));
                Map<String, Object> data = listChapters(companion, includeQuests, group, limit);
                yield AdapterRegistry.CallResult.success(id(), action, "Listed FTB Quests chapters.", data);
            }
            case "get_progress" -> {
                String chapterId = stringParam(params, "chapter_id");
                String questId = stringParam(params, "quest_id");
                String status = stringParamOrDefault(params, "status", "all");
                int limit = clampLimit(intParam(params, "limit", DEFAULT_LIMIT));
                Map<String, Object> data = readProgress(companion, chapterId, questId, status, limit);
                yield AdapterRegistry.CallResult.success(id(), action, "Read FTB Quests progress.", data);
            }
            case "claim_reward", "claim_rewards" -> {
                String questId = stringParam(params, "quest_id");
                String rewardId = stringParam(params, "reward_id");
                boolean claimAll = boolParam(params, "claim_all", false);
                Map<String, Object> data = claimRewards(companion, questId, rewardId, claimAll);
                boolean ok = Boolean.TRUE.equals(data.get("ok"));
                String msg = ok
                        ? "Claimed " + data.getOrDefault("claimed_count", 0) + " quest reward(s)."
                        : String.valueOf(data.getOrDefault("reason", "claim_failed"));
                yield new AdapterRegistry.CallResult(ok, ok ? "ok" : String.valueOf(data.getOrDefault("reason", "claim_failed")),
                        id(), action, msg, data);
            }
            default -> AdapterRegistry.CallResult.unsupported(id(), action);
        };
    }

    @Override
    public Map<String, Object> listChapters(
            ServerPlayer companion,
            boolean includeQuests,
            @Nullable String groupFilter,
            int limit
    ) {
        Optional<ServerQuestFile> fileOpt = ServerQuestFile.getInstance();
        if (fileOpt.isEmpty()) {
            return unavailable("quest_file_not_loaded", "chapters");
        }
        ServerQuestFile file = fileOpt.get();
        Optional<TeamData> teamDataOpt = file.getTeamData(companion);
        if (teamDataOpt.isEmpty()) {
            return unavailable("team_data_unavailable", "chapters");
        }
        TeamData teamData = teamDataOpt.get();
        UUID playerUuid = companion.getUUID();
        String normalizedGroup = groupFilter == null || groupFilter.isBlank()
                ? null
                : groupFilter.trim().toLowerCase(Locale.ROOT);
        int safeLimit = clampLimit(limit);

        List<Chapter> chapters = new ArrayList<>(file.getAllChapters());
        chapters.sort(Comparator.comparingInt(Chapter::getIndex));

        List<Map<String, Object>> serializedChapters = new ArrayList<>();
        int totalQuestsAll = 0;
        int completedQuestsAll = 0;
        int unclaimedAll = 0;

        for (Chapter chapter : chapters) {
            if (chapter.isAlwaysInvisible()) {
                continue;
            }
            if (!chapter.isVisible(teamData) && !teamData.isStarted(chapter)) {
                continue;
            }
            ChapterGroup group = chapter.getGroup();
            String groupTitle = group != null && !group.isDefaultGroup() ? group.getTitle().getString() : "";
            String groupId = group != null && !group.isDefaultGroup() ? group.getCodeString() : "";
            if (normalizedGroup != null) {
                boolean matchesTitle = groupTitle.toLowerCase(Locale.ROOT).contains(normalizedGroup);
                boolean matchesId = groupId.equalsIgnoreCase(normalizedGroup);
                if (!matchesTitle && !matchesId) {
                    continue;
                }
            }

            int totalQuests = 0;
            int completedQuests = 0;
            int canStartQuests = 0;
            int unclaimedRewards = 0;
            List<Map<String, Object>> compactQuests = includeQuests ? new ArrayList<>() : null;

            for (Quest quest : chapter.getQuests()) {
                if (!quest.isVisible(teamData) && !teamData.isStarted(quest)) {
                    continue;
                }
                totalQuests++;
                boolean completed = teamData.isCompleted(quest);
                boolean canStart = !completed && teamData.canStartTasks(quest);
                int questUnclaimed = countUnclaimedRewards(teamData, playerUuid, quest);
                if (completed) {
                    completedQuests++;
                }
                if (canStart) {
                    canStartQuests++;
                }
                unclaimedRewards += questUnclaimed;

                if (compactQuests != null && compactQuests.size() < 40) {
                    Map<String, Object> qMap = new LinkedHashMap<>();
                    qMap.put("id", quest.getCodeString());
                    qMap.put("title", quest.getTitle().getString());
                    qMap.put("completed", completed);
                    qMap.put("started", teamData.isStarted(quest));
                    qMap.put("can_start", canStart);
                    qMap.put("progress_pct", teamData.getRelativeProgress(quest));
                    qMap.put("unclaimed_rewards", questUnclaimed);
                    compactQuests.add(qMap);
                }
            }

            totalQuestsAll += totalQuests;
            completedQuestsAll += completedQuests;
            unclaimedAll += unclaimedRewards;

            if (serializedChapters.size() >= safeLimit) {
                continue;
            }
            Map<String, Object> cMap = new LinkedHashMap<>();
            cMap.put("id", chapter.getCodeString());
            cMap.put("title", chapter.getTitle().getString());
            cMap.put("subtitle", joinSubtitle(chapter));
            cMap.put("group", groupTitle);
            cMap.put("group_id", groupId);
            cMap.put("order", chapter.getIndex());
            cMap.put("total_quests", totalQuests);
            cMap.put("completed_quests", completedQuests);
            cMap.put("can_start_quests", canStartQuests);
            cMap.put("unclaimed_rewards", unclaimedRewards);
            if (includeQuests) {
                cMap.put("quests", compactQuests);
            }
            serializedChapters.add(cMap);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("chapters_count", serializedChapters.size());
        summary.put("total_quests", totalQuestsAll);
        summary.put("completed_quests", completedQuestsAll);
        summary.put("unclaimed_rewards", unclaimedAll);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("available", true);
        root.put("reason", "ok");
        root.put("team_name", teamData.getName());
        root.put("summary", summary);
        root.put("chapters", serializedChapters);
        return root;
    }

    @Override
    public Map<String, Object> readProgress(
            ServerPlayer companion,
            @Nullable String chapterId,
            @Nullable String questId,
            String statusFilter,
            int limit
    ) {
        Optional<ServerQuestFile> fileOpt = ServerQuestFile.getInstance();
        if (fileOpt.isEmpty()) {
            return unavailable("quest_file_not_loaded", "quests");
        }
        ServerQuestFile file = fileOpt.get();
        Optional<TeamData> teamDataOpt = file.getTeamData(companion);
        if (teamDataOpt.isEmpty()) {
            return unavailable("team_data_unavailable", "quests");
        }
        TeamData teamData = teamDataOpt.get();
        UUID playerUuid = companion.getUUID();
        HolderLookup.Provider lookup = companion.registryAccess();
        String filter = statusFilter == null || statusFilter.isBlank()
                ? "all"
                : statusFilter.trim().toLowerCase(Locale.ROOT);
        int safeLimit = clampLimit(limit);

        List<Quest> candidates = new ArrayList<>();
        if (questId != null && !questId.isBlank()) {
            Optional<Long> parsed = parseQuestObjectId(questId);
            if (parsed.isPresent()) {
                Quest q = file.getQuest(parsed.get());
                if (q != null) {
                    candidates.add(q);
                }
            }
        } else {
            Long chapterLongId = (chapterId != null && !chapterId.isBlank())
                    ? parseQuestObjectId(chapterId).orElse(null)
                    : null;
            for (Chapter chapter : file.getAllChapters()) {
                if (chapter.isAlwaysInvisible()) {
                    continue;
                }
                if (chapterLongId != null && chapter.id != chapterLongId) {
                    continue;
                }
                if (!chapter.isVisible(teamData) && !teamData.isStarted(chapter)) {
                    continue;
                }
                candidates.addAll(chapter.getQuests());
            }
        }

        int totalCount = 0;
        int openCount = 0;
        int inProgressCount = 0;
        int completedCount = 0;
        int unclaimedQuestCount = 0;
        int unclaimedRewardCount = 0;
        List<Map<String, Object>> rows = new ArrayList<>();

        for (Quest quest : candidates) {
            if (!quest.isVisible(teamData) && !teamData.isStarted(quest) && (questId == null || questId.isBlank())) {
                continue;
            }
            boolean completed = teamData.isCompleted(quest);
            boolean started = teamData.isStarted(quest);
            boolean canStart = !completed && teamData.canStartTasks(quest);
            int unclaimed = countUnclaimedRewards(teamData, playerUuid, quest);

            totalCount++;
            if (completed) {
                completedCount++;
            } else if (started) {
                inProgressCount++;
                openCount++;
            } else if (canStart) {
                openCount++;
            }
            if (unclaimed > 0) {
                unclaimedQuestCount++;
                unclaimedRewardCount += unclaimed;
            }

            if (!matchesStatusFilter(filter, completed, started, canStart, unclaimed)) {
                continue;
            }
            if (rows.size() >= safeLimit) {
                continue;
            }
            rows.add(serializeQuest(quest, teamData, playerUuid, lookup, completed, started, canStart, unclaimed));
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total_quests", totalCount);
        summary.put("open_quests", openCount);
        summary.put("in_progress_quests", inProgressCount);
        summary.put("completed_quests", completedCount);
        summary.put("unclaimed_quests", unclaimedQuestCount);
        summary.put("unclaimed_rewards", unclaimedRewardCount);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("available", true);
        root.put("reason", "ok");
        root.put("team_name", teamData.getName());
        root.put("status_filter", filter);
        root.put("summary", summary);
        root.put("quests", rows);
        return root;
    }

    @Override
    public Map<String, Object> claimRewards(
            ServerPlayer companion,
            @Nullable String questId,
            @Nullable String rewardId,
            boolean claimAll
    ) {
        Optional<ServerQuestFile> fileOpt = ServerQuestFile.getInstance();
        if (fileOpt.isEmpty()) {
            return claimFailure("quest_file_not_loaded", false);
        }
        ServerQuestFile file = fileOpt.get();
        Optional<TeamData> teamDataOpt = file.getTeamData(companion);
        if (teamDataOpt.isEmpty()) {
            return claimFailure("team_data_unavailable", false);
        }
        TeamData teamData = teamDataOpt.get();
        UUID playerUuid = companion.getUUID();

        List<Reward> toClaim = new ArrayList<>();
        if (rewardId != null && !rewardId.isBlank()) {
            Optional<Long> parsed = parseQuestObjectId(rewardId);
            if (parsed.isEmpty()) {
                return claimFailure("invalid_reward_id", true);
            }
            Reward reward = file.getReward(parsed.get());
            if (reward == null) {
                return claimFailure("reward_not_found", true);
            }
            if (!teamData.isCompleted(reward.getQuest())) {
                return claimFailure("quest_not_completed", true);
            }
            if (teamData.isRewardClaimed(playerUuid, reward)) {
                return claimFailure("reward_already_claimed", true);
            }
            toClaim.add(reward);
        } else if (questId != null && !questId.isBlank()) {
            Optional<Long> parsed = parseQuestObjectId(questId);
            if (parsed.isEmpty()) {
                return claimFailure("invalid_quest_id", true);
            }
            Quest quest = file.getQuest(parsed.get());
            if (quest == null) {
                return claimFailure("quest_not_found", true);
            }
            if (!teamData.isCompleted(quest)) {
                return claimFailure("quest_not_completed", true);
            }
            for (Reward reward : quest.getRewards()) {
                if (!teamData.isRewardClaimed(playerUuid, reward)) {
                    toClaim.add(reward);
                }
            }
            if (toClaim.isEmpty()) {
                return claimFailure("no_unclaimed_rewards", true);
            }
        } else if (claimAll) {
            for (Chapter chapter : file.getAllChapters()) {
                for (Quest quest : chapter.getQuests()) {
                    if (!teamData.isCompleted(quest)) {
                        continue;
                    }
                    for (Reward reward : quest.getRewards()) {
                        if (reward.getExcludeFromClaimAll()) {
                            continue;
                        }
                        if (!teamData.isRewardClaimed(playerUuid, reward)) {
                            toClaim.add(reward);
                        }
                    }
                }
            }
        } else {
            return claimFailure("missing_quest_or_reward_id", true);
        }

        List<Map<String, Object>> claimed = new ArrayList<>();
        for (Reward reward : toClaim) {
            Quest quest = reward.getQuest();
            try {
                teamData.claimReward(companion, reward, false);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("quest_id", quest.getCodeString());
                entry.put("quest_title", quest.getTitle().getString());
                entry.put("reward_id", reward.getCodeString());
                entry.put("reward_type", reward.getType().getTypeId().toString());
                entry.put("title", reward.getTitle().getString());
                entry.put("team_reward", reward.isTeamReward());
                entry.put("claimed", teamData.isRewardClaimed(playerUuid, reward));
                claimed.add(entry);
            } catch (Throwable t) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("quest_id", quest.getCodeString());
                entry.put("reward_id", reward.getCodeString());
                entry.put("claimed", false);
                entry.put("error", t.getClass().getSimpleName());
                claimed.add(entry);
            }
        }

        int claimedCount = 0;
        for (Map<String, Object> entry : claimed) {
            if (Boolean.TRUE.equals(entry.get("claimed"))) {
                claimedCount++;
            }
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", claimedCount > 0 || (claimAll && toClaim.isEmpty()));
        root.put("available", true);
        root.put("reason", claimedCount > 0 ? "ok" : (claimAll && toClaim.isEmpty() ? "no_unclaimed_rewards" : "claim_failed"));
        root.put("team_name", teamData.getName());
        root.put("claimed_count", claimedCount);
        root.put("claimed", claimed);
        return root;
    }

    @Override
    public QuestOpportunitySummary summarizeOpenQuests(ServerPlayer companion, int maxQuests) {
        Optional<ServerQuestFile> fileOpt = ServerQuestFile.getInstance();
        if (fileOpt.isEmpty()) {
            return null;
        }
        ServerQuestFile file = fileOpt.get();
        Optional<TeamData> teamDataOpt = file.getTeamData(companion);
        if (teamDataOpt.isEmpty()) {
            return null;
        }
        TeamData teamData = teamDataOpt.get();
        UUID playerUuid = companion.getUUID();
        int cap = Math.max(1, Math.min(10, maxQuests));

        int unclaimedCount = 0;
        int openCount = 0;
        List<Map<String, Object>> unclaimedRows = new ArrayList<>();
        List<Map<String, Object>> openRows = new ArrayList<>();

        List<Chapter> chapters = new ArrayList<>(file.getAllChapters());
        chapters.sort(Comparator.comparingInt(Chapter::getIndex));

        for (Chapter chapter : chapters) {
            if (chapter.isAlwaysInvisible()) {
                continue;
            }
            if (!chapter.isVisible(teamData) && !teamData.isStarted(chapter)) {
                continue;
            }
            String chapterTitle = chapter.getTitle().getString();
            for (Quest quest : chapter.getQuests()) {
                boolean completed = teamData.isCompleted(quest);
                boolean started = teamData.isStarted(quest);
                boolean canStart = !completed && teamData.canStartTasks(quest);
                int unclaimed = countUnclaimedRewards(teamData, playerUuid, quest);

                if (unclaimed > 0) {
                    unclaimedCount += unclaimed;
                    if (unclaimedRows.size() < cap) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("quest_id", quest.getCodeString());
                        row.put("title", quest.getTitle().getString());
                        row.put("chapter_id", chapter.getCodeString());
                        row.put("chapter_title", chapterTitle);
                        row.put("unclaimed_rewards", unclaimed);
                        unclaimedRows.add(row);
                    }
                }

                if (!completed && (started || canStart)) {
                    openCount++;
                    if (openRows.size() < cap) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("quest_id", quest.getCodeString());
                        row.put("title", quest.getTitle().getString());
                        row.put("chapter_id", chapter.getCodeString());
                        row.put("chapter_title", chapterTitle);
                        row.put("started", started);
                        row.put("progress_pct", teamData.getRelativeProgress(quest));
                        openRows.add(row);
                    }
                }
            }
        }

        return new QuestOpportunitySummary(teamData.getName(), unclaimedCount, openCount, unclaimedRows, openRows);
    }

    private static Map<String, Object> serializeQuest(
            Quest quest,
            TeamData teamData,
            UUID playerUuid,
            HolderLookup.Provider lookup,
            boolean completed,
            boolean started,
            boolean canStart,
            int unclaimedCount
    ) {
        Chapter chapter = quest.getChapter();
        Map<String, Object> qMap = new LinkedHashMap<>();
        qMap.put("id", quest.getCodeString());
        qMap.put("chapter_id", chapter != null ? chapter.getCodeString() : null);
        qMap.put("chapter_title", chapter != null ? chapter.getTitle().getString() : null);
        qMap.put("title", quest.getTitle().getString());
        qMap.put("subtitle", quest.getRawSubtitle() == null ? "" : quest.getRawSubtitle());
        qMap.put("description", extractRawDescription(quest.getRawDescription()));
        qMap.put("optional", quest.isOptional());
        qMap.put("completed", completed);
        qMap.put("started", started);
        qMap.put("can_start", canStart);
        qMap.put("progress_pct", teamData.getRelativeProgress(quest));
        qMap.put("unclaimed_rewards", unclaimedCount);

        List<Map<String, Object>> tasks = new ArrayList<>();
        Collection<Task> rawTasks = quest.getTasks();
        for (Task task : rawTasks) {
            long progress = teamData.getProgress(task);
            long max = task.getMaxProgress();
            Map<String, Object> tMap = new LinkedHashMap<>();
            tMap.put("id", task.getCodeString());
            tMap.put("type", task.getType().getTypeId().toString());
            tMap.put("title", task.getTitle().getString());
            tMap.put("progress", progress);
            tMap.put("max_progress", max);
            tMap.put("completed", teamData.isCompleted(task));
            tasks.add(tMap);
        }
        qMap.put("tasks", tasks);

        List<Map<String, Object>> rewards = new ArrayList<>();
        for (Reward reward : quest.getRewards()) {
            boolean claimed = teamData.isRewardClaimed(playerUuid, reward);
            Map<String, Object> rMap = new LinkedHashMap<>();
            rMap.put("id", reward.getCodeString());
            rMap.put("type", reward.getType().getTypeId().toString());
            rMap.put("title", reward.getTitle().getString());
            rMap.put("team_reward", reward.isTeamReward());
            rMap.put("claimed", claimed);
            rMap.put("claimable", completed && !claimed);
            rewards.add(rMap);
        }
        qMap.put("rewards", rewards);
        return qMap;
    }

    private static int countUnclaimedRewards(TeamData teamData, UUID playerUuid, Quest quest) {
        if (!teamData.isCompleted(quest)) {
            return 0;
        }
        int count = 0;
        for (Reward reward : quest.getRewards()) {
            if (!teamData.isRewardClaimed(playerUuid, reward)) {
                count++;
            }
        }
        return count;
    }

    private static boolean matchesStatusFilter(
            String filter,
            boolean completed,
            boolean started,
            boolean canStart,
            int unclaimed
    ) {
        return switch (filter) {
            case "open" -> !completed && (started || canStart);
            case "in_progress" -> !completed && started;
            case "completed" -> completed;
            case "unclaimed" -> unclaimed > 0;
            default -> true;
        };
    }

    private static String joinSubtitle(Chapter chapter) {
        List<String> lines = chapter.getRawSubtitle();
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        return String.join(" ", lines).trim();
    }

    private static List<String> extractRawDescription(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String line : raw) {
            if (out.size() >= 12) {
                break;
            }
            if (line == null) {
                continue;
            }
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static Optional<Long> parseQuestObjectId(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String trimmed = raw.trim();
        Optional<Long> hex = QuestObjectBase.parseHexId(trimmed);
        if (hex.isPresent()) {
            return hex;
        }
        try {
            long parsed = QuestObjectBase.parseCodeString(trimmed);
            return parsed != 0L ? Optional.of(parsed) : Optional.empty();
        } catch (Throwable t) {
            return Optional.empty();
        }
    }

    private static Map<String, Object> unavailable(String reason, String listKey) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("available", false);
        root.put("reason", reason);
        root.put("team_name", null);
        root.put(listKey, List.of());
        return root;
    }

    private static Map<String, Object> claimFailure(String reason, boolean available) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", false);
        root.put("available", available);
        root.put("reason", reason);
        root.put("claimed_count", 0);
        root.put("claimed", List.of());
        return root;
    }

    private static int clampLimit(int raw) {
        if (raw <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(raw, MAX_LIMIT);
    }

    @Nullable
    private static String stringParam(Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private static String stringParamOrDefault(Map<String, Object> params, String key, String fallback) {
        String s = stringParam(params, key);
        return s == null ? fallback : s;
    }

    private static boolean boolParam(Map<String, Object> params, String key, boolean fallback) {
        Object value = params.get(key);
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            return Boolean.parseBoolean(s.trim());
        }
        return fallback;
    }

    private static int intParam(Map<String, Object> params, String key, int fallback) {
        Object value = params.get(key);
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
