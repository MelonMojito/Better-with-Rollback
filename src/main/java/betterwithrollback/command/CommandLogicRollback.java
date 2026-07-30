package betterwithrollback.command;

import betterwithrollback.BetterWithRollback;
import betterwithrollback.RollbackManager;
import betterwithrollback.config.Data;
import melib.util.Feedback;
import betterwithrollback.util.RollbackUtil;
import com.mojang.brigadier.Command;
import com.mojang.nbt.NbtIo;
import com.mojang.nbt.tags.CompoundTag;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.net.command.TextFormatting;
import net.minecraft.core.net.packet.PacketBlockRegionUpdate;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.entity.player.PlayerServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static betterwithrollback.RollbackManager.*;

public class CommandLogicRollback {

	private static class PendingRollback {
		final int dimensionId;
		final int x1, z1, x2, z2;
		final boolean area;
		final List<Map.Entry<Long, File>> captures;

		PendingRollback(int dimensionId, int x1, int z1, int x2, int z2, boolean area, List<Map.Entry<Long, File>> captures) {
			this.dimensionId = dimensionId;
			this.x1 = x1;
			this.z1 = z1;
			this.x2 = x2;
			this.z2 = z2;
			this.area = area;
			this.captures = captures;
		}
	}

	//capture list each player last requested, consumed by /rollback apply and /rollback archive
	private static final Map<UUID, PendingRollback> pendingRollbacks = new HashMap<>();

	private static @NotNull SimpleDateFormat captureDateFormat() {
		return new SimpleDateFormat("MMM/dd/yyyy HH:mm:ss");
	}

	private static void listCaptures(@NotNull PlayerServer sender, PendingRollback pending) {
		pendingRollbacks.put(sender.uuid, pending);
		SimpleDateFormat sdf = captureDateFormat();

		String header = pending.area
			? "Captures for Chunks [" + pending.x1 + ", " + pending.z1 + "] - [" + pending.x2 + ", " + pending.z2 + "]:"
			: "Captures for Chunk [" + pending.x1 + ", " + pending.z1 + "]:";
		sender.sendMessage(TextFormatting.GRAY + "< " + TextFormatting.LIGHT_GRAY + header + TextFormatting.GRAY + " >" + TextFormatting.LIGHT_GRAY + " (" + ZoneId.systemDefault() + ")");

		int i = 1;
		for (Map.Entry<Long, File> capture : pending.captures) {
			String kind = capture.getValue().getName().endsWith(".dat") ? "Snapshot" : "Backup";
			TextFormatting color = capture.getValue().getName().endsWith(".dat") ? TextFormatting.LIGHT_BLUE : TextFormatting.CYAN;
			String archived = RollbackManager.isArchived(capture.getValue()) ? TextFormatting.ORANGE + " *archived" : "";
			sender.sendMessage(TextFormatting.GRAY + "  " + i + ") " + color + kind + " [" + sdf.format(capture.getKey()) + "]" + archived);
			i++;
		}
		sender.sendMessage(TextFormatting.GRAY + "Use " + TextFormatting.ORANGE + "/rollback apply <number>" + TextFormatting.GRAY + " to roll back, " + TextFormatting.ORANGE + "/rollback archive <number>" + TextFormatting.GRAY + " to protect");
	}

	public static int rollback(@NotNull PlayerServer sender) {
		int x1 = sender.chunkCoordX;
		int z1 = sender.chunkCoordZ;

		LinkedHashMap<Long, File> captures = RollbackManager.getSortedCaptures(sender.world, x1, z1);
		if (captures.isEmpty()) {
			Feedback.error(sender, "No Captures Found for this Chunk!");
			return 0;
		}

		listCaptures(sender, new PendingRollback(sender.world.dimension.id, x1, z1, x1, z1, false, new ArrayList<>(captures.entrySet())));
		return Command.SINGLE_SUCCESS;
	}

	public static int rollbackArea(@NotNull PlayerServer sender, int x1, int z1, int x2, int z2) {
		//use whichever chunk in the area has the most captures as the list to choose from
		Map<Long, File> captures = null;
		for (int[] coords : RollbackUtil.getChunkGridFromCorners(x1, z1, x2, z2)) {
			Map<Long, File> _captures = RollbackManager.getSortedCaptures(sender.world, coords[0], coords[1]);
			if (captures == null || captures.size() < _captures.size()) {
				captures = _captures;
			}
		}
		if (captures == null || captures.isEmpty()) {
			Feedback.error(sender, "No Captures Found for this Area!");
			return 0;
		}

		listCaptures(sender, new PendingRollback(sender.world.dimension.id, x1, z1, x2, z2, true, new ArrayList<>(captures.entrySet())));
		return Command.SINGLE_SUCCESS;
	}

	/** Shared validation for the commands that act on a number from the last capture list. */
	private static Map.@Nullable Entry<Long, File> resolveCapture(@NotNull PlayerServer sender, int captureNumber, boolean requireExists) {
		PendingRollback pending = pendingRollbacks.get(sender.uuid);
		if (pending == null) {
			Feedback.error(sender, "No Capture List! (Use /rollback or /rollback area first)");
			return null;
		}
		if (pending.dimensionId != sender.world.dimension.id) {
			Feedback.error(sender, "Capture List is for another Dimension! (Re-run /rollback)");
			return null;
		}
		if (captureNumber < 1 || captureNumber > pending.captures.size()) {
			Feedback.error(sender, "Invalid Capture Number! (1-" + pending.captures.size() + ")");
			return null;
		}

		Map.Entry<Long, File> capture = pending.captures.get(captureNumber - 1);
		if (requireExists && !capture.getValue().isFile()) {
			Feedback.error(sender, "Capture no longer exists! (Re-run /rollback)");
			return null;
		}
		return capture;
	}

	public static int rollbackApply(@NotNull PlayerServer sender, int captureNumber) {
		Map.Entry<Long, File> capture = resolveCapture(sender, captureNumber, true);
		if (capture == null) return 0;

		PendingRollback pending = pendingRollbacks.get(sender.uuid);
		SimpleDateFormat sdf = captureDateFormat();

		if (pending.area) {
			RollbackManager.rollbackChunkArea(sender, RollbackUtil.getChunkGridFromCorners(pending.x1, pending.z1, pending.x2, pending.z2), capture);
			Feedback.success(sender, "%s "+ TextFormatting.ORANGE + "- %s Rolled Back to " + TextFormatting.ORANGE + "~%s", pending.x1 + ", " + pending.z1, pending.x2 + ", " + pending.z2, sdf.format(capture.getKey()));
			return Command.SINGLE_SUCCESS;
		}

		int x1 = pending.x1;
		int z1 = pending.z1;
		for (Entity entity : sender.world.getLoadedEntityList()) {
			if (entity.chunkCoordX == x1 && entity.chunkCoordZ == z1) {
				if (!(entity instanceof Player)) {
					entity.remove();
				}
			}
		}
		if (capture.getValue().getName().endsWith(".dat")) {
			try {
				CompoundTag tag = NbtIo.readCompressed(Files.newInputStream(capture.getValue().toPath()));
				rollbackChunk(sender.world.getChunkFromChunkCoords(x1, z1), tag);
			} catch (IOException e) {
				Feedback.error(sender, "Failed to read Capture! (See server log)");
				BetterWithRollback.LOGGER.error("IOException occurred trying to read compressed data from Chunk File: {}", capture.getValue(), e);
				return 0;
			}
		} else {
			File backupRoot = RollbackManager.getBackupRootFromRegionFile(capture.getValue());
			if (backupRoot == null) {
				Feedback.error(sender, "Could not locate the Backup folder for that Capture!");
				return 0;
			}
			Chunk chunk = sender.world.getChunkFromChunkCoords(x1, z1);
			rollbackChunkFromBackup(chunk, backupRoot);
		}
		MinecraftServer.getInstance().playerList.sendPacketToAllPlayersInDimension(new PacketBlockRegionUpdate(x1 * 16, 0, z1 * 16, 16, 256, 16, sender.world), sender.world.dimension.id);
		Feedback.success(sender, "%s Rolled Back to %s", x1 + ", " + z1, sdf.format(capture.getKey()));
		return Command.SINGLE_SUCCESS;
	}

	public static int rollbackArchive(@NotNull PlayerServer sender, int captureNumber) {
		Map.Entry<Long, File> capture = resolveCapture(sender, captureNumber, false);
		if (capture == null) return 0;

		if (RollbackManager.isArchived(capture.getValue())) {
			Feedback.error(sender, "That Capture is already Archived!");
			return 0;
		}

		String kind = capture.getValue().getName().endsWith(".dat") ? "Snapshot" : "Backup";
		try {
			File archived = RollbackManager.archiveCapture(sender.world, capture.getValue());
			if (archived == null) {
				Feedback.error(sender, "Could not Archive that Capture! (See server log)");
				return 0;
			}
			//the pending list now points at stale paths
			pendingRollbacks.remove(sender.uuid);
			Feedback.success(sender, "Archived %s from %s - it will never be pruned", kind, captureDateFormat().format(capture.getKey()));
			return Command.SINGLE_SUCCESS;
		} catch (IOException e) {
			Feedback.error(sender, "Failed to Archive Capture! (See server log)");
			BetterWithRollback.LOGGER.error("Failed to archive capture {}", capture.getValue(), e);
			return 0;
		}
	}

	public static int rollbackUnarchive(@NotNull PlayerServer sender, int captureNumber) {
		Map.Entry<Long, File> capture = resolveCapture(sender, captureNumber, false);
		if (capture == null) return 0;

		if (!RollbackManager.isArchived(capture.getValue())) {
			Feedback.error(sender, "That Capture is not Archived!");
			return 0;
		}

		String kind = capture.getValue().getName().endsWith(".dat") ? "Snapshot" : "Backup";
		try {
			File restored = RollbackManager.unarchiveCapture(sender.world, capture.getValue());
			if (restored == null) {
				Feedback.error(sender, "Could not Unarchive that Capture! (See server log)");
				return 0;
			}
			pendingRollbacks.remove(sender.uuid);
			Feedback.destructive(sender, "Unarchived %s from %s - it can be pruned again", kind, captureDateFormat().format(capture.getKey()));
			return Command.SINGLE_SUCCESS;
		} catch (IOException e) {
			Feedback.error(sender, "Failed to Unarchive Capture! (See server log)");
			BetterWithRollback.LOGGER.error("Failed to unarchive capture {}", capture.getValue(), e);
			return 0;
		}
	}

	public static int rollbackStatus(@NotNull PlayerServer sender) {
		long used = RollbackManager.getTrackedSize();
		long limit = RollbackUtil.parseSize(Data.MainConfig.config().sizeLimit);
		long archived = RollbackUtil.sizeOf(RollbackManager.archiveDir);

		sender.sendMessage(TextFormatting.GRAY + "< " + TextFormatting.LIGHT_GRAY + "Rollback Storage:" + TextFormatting.GRAY + " >");
		sender.sendMessage(TextFormatting.GRAY + "  > " + TextFormatting.LIGHT_GRAY + "Snapshots + Backups: " + TextFormatting.GRAY + "["
			+ TextFormatting.LIGHT_GRAY + RollbackUtil.formatSize(used) + TextFormatting.GRAY + " / "
			+ TextFormatting.LIGHT_GRAY + (limit == RollbackUtil.UNLIMITED ? "unlimited" : RollbackUtil.formatSize(limit)) + TextFormatting.GRAY + "]");
		sender.sendMessage(TextFormatting.GRAY + "  > " + TextFormatting.LIGHT_GRAY + "Archived (never pruned): " + TextFormatting.GRAY + "["
			+ TextFormatting.LIGHT_GRAY + RollbackUtil.formatSize(archived) + TextFormatting.GRAY + "]");
		sender.sendMessage(TextFormatting.GRAY + "  > " + TextFormatting.LIGHT_GRAY + "Auto Snapshots: " + TextFormatting.GRAY + "["
			+ TextFormatting.LIGHT_GRAY + Data.MainConfig.config().snapshotsEnabled + TextFormatting.GRAY + "]"
			+ TextFormatting.LIGHT_GRAY + " Auto Backups: " + TextFormatting.GRAY + "["
			+ TextFormatting.LIGHT_GRAY + Data.MainConfig.config().backupsEnabled + TextFormatting.GRAY + "]");
		sender.sendMessage(TextFormatting.GRAY + "<>");
		return Command.SINGLE_SUCCESS;
	}

	public static int rollbackTakeSnapshot(PlayerServer sender) {
		Feedback.success(sender, "Taking a Snapshot!");
		takeSnapshot();
		return Command.SINGLE_SUCCESS;
	}

	public static int rollbackTakeBackup(PlayerServer sender) {
		Feedback.success(sender, "Taking a Backup!");
		takeBackup();
		return Command.SINGLE_SUCCESS;
	}

	public static int rollbackPruneSnapshots(PlayerServer sender) {
		Feedback.destructive(sender, "Pruning Snapshots..");
		pruneSnapshots();
		return Command.SINGLE_SUCCESS;
	}

	public static int rollbackPruneBackups(PlayerServer sender) {
		Feedback.destructive(sender, "Pruning Backups..");
		pruneBackups();
		return Command.SINGLE_SUCCESS;
	}

	public static int toggleAutoSnapshots(PlayerServer sender) {
		if(Data.MainConfig.config().snapshotsEnabled){
			Data.MainConfig.config().snapshotsEnabled = false;
			Data.MainConfig.save();
			Feedback.destructive(sender, "Automatic Snapshots Disabled");
		} else {
			Data.MainConfig.config().snapshotsEnabled = true;
			Data.MainConfig.save();
			Feedback.success(sender, "Automatic Snapshots Enabled!");
		}
		return Command.SINGLE_SUCCESS;
	}

	public static int toggleAutoBackups(PlayerServer sender) {
		if(Data.MainConfig.config().backupsEnabled){
			Data.MainConfig.config().backupsEnabled = false;
			Data.MainConfig.save();
			Feedback.destructive(sender, "Automatic Backups Disabled");
		} else {
			Data.MainConfig.config().backupsEnabled = true;
			Data.MainConfig.save();
			Feedback.success(sender, "Automatic Backups Enabled!");
		}
		return Command.SINGLE_SUCCESS;
	}
}
