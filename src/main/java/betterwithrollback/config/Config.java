package betterwithrollback.config;

public class Config {

	public boolean snapshotsEnabled = true;
	public boolean backupsEnabled = true;

	public int timeBetweenSnapshots = 300; //Seconds
	public int timeBetweenBackups = 12; //Hours
	public int timeBetweenBackupPruning = 96; //Hours
	public int timeBetweenSnapshotPruning = 12; //Hours

	//the newest N captures are never pruned, whatever the limits say
	public int snapshotsImmune = 8;
	public int backupsImmune = 4;

	//max captures kept: snapshots are counted per chunk, backups server-wide. 0 or less = unlimited
	public int snapshotsLimit = 16;
	public int backupsLimit = 8;

	//total disk budget for rollbackdata, excluding the archive. Accepts KB/MB/GB/TB, or "" for unlimited
	public String sizeLimit = "50GB";

	//timestamps of the last run of each timer, persisted so they survive restarts
	public double lastSnapshot = 0;
	public double lastBackup = 0;
	public double lastBackupPrune = 0;
	public double lastSnapshotPrune = 0;
}
