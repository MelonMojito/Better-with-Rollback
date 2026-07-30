package betterwithrollback.config;

import betterwithrollback.BetterWithRollback;
import com.b100.utils.FileUtils;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.stream.JsonReader;
import net.fabricmc.loader.api.FabricLoader;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;

public class Data {

	public static Gson gson = new GsonBuilder().setPrettyPrinting().create();

	public static class MainConfig {
		public static Config config = new Config();
		private static final String configDir = FabricLoader.getInstance().getConfigDir() + "/" + BetterWithRollback.MOD_ID;

		public static void save(){
			File file = FileUtils.createNewFile(new File(configDir, "config.json"));
			try (FileWriter writer = new FileWriter(file)) {
				gson.toJson(config, Config.class, writer);
			} catch (IOException e) {
				BetterWithRollback.LOGGER.error("Config failed to save!");
			}
		}
		public static void reload(){
			File configFile = new File(configDir, "config.json");
			if(!configFile.exists()){
				save();
				return;
			}
			try {
				Config loaded = gson.fromJson(new JsonReader(new FileReader(configFile)), Config.class);
				if(loaded != null){
					config = loaded;
				}
			} catch (FileNotFoundException e) {
				BetterWithRollback.LOGGER.error("Could not reload Config!");
			}
		}
	}
}
