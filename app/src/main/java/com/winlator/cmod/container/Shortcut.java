    package com.winlator.cmod.container;

    import android.graphics.Bitmap;
    import android.graphics.BitmapFactory;
    import android.util.Log;

    import com.winlator.cmod.core.FileUtils;
    import com.winlator.cmod.core.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
    import org.json.JSONException;
    import org.json.JSONObject;

    import java.io.File;
    import java.util.ArrayList;
    import java.util.Iterator;
    import java.util.List;
    import java.util.UUID;

    public class Shortcut {
        public final Container container;
        public final String name;
        public final String path;
        public Bitmap icon;
        public final File file;
        public File iconFile;
        public final String wmClass;
        private final JSONObject extraData = new JSONObject();
        private Bitmap coverArt; // Changed to private to use getter method
        private String customCoverArtPath; // Path to custom cover art

        private static final String COVER_ART_DIR = "app_data/cover_arts/"; // Removed leading "/" to keep it relative

        public Shortcut(Container container, File file) {

            this.container = container;
            this.file      = file;

            String execArgs = "";
            Bitmap icon     = null;
            File   iconFile = null;
            String wmClass  = "";

            File[] iconDirs = { container.getIconsDir(64),
                    container.getIconsDir(48),
                    container.getIconsDir(32),
                    container.getIconsDir(16) };

            boolean seenDesktopEntry = false;

            String section = "";
            int index;

            for (String line : FileUtils.readLines(file)) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;

                if (line.startsWith("[")) {
                    section = line.substring(1, line.indexOf(']'));
                    if ("Desktop Entry".equals(section)) seenDesktopEntry = true;
                    continue;
                }

                index = line.indexOf('=');
                if (index == -1) continue;
                String key   = line.substring(0, index);
                String value = line.substring(index + 1);

                if ("Desktop Entry".equals(section)) {
                    if (key.equals("Exec"))  execArgs = value;
                    if (key.equals("Icon")) {
                        for (File d : iconDirs) {
                            iconFile = new File(d, value + ".png");
                            if (iconFile.isFile()) { icon = BitmapFactory.decodeFile(iconFile.getPath()); break; }
                        }
                    }
                    if (key.equals("StartupWMClass")) wmClass = value;
                }
                else if ("Extra Data".equals(section)) {
                    try { extraData.put(key, value); } catch (JSONException ignored) {}
                }
            }

            if (!seenDesktopEntry) {
                Log.w("Shortcut", "Ignoring malformed shortcut (no [Desktop Entry]): "
                        + file.getName());
                throw new IllegalArgumentException("Malformed .desktop file");
            }

            int winePos = execArgs.lastIndexOf("wine ");
            if (winePos != -1) {
                this.path = StringUtils.unescape(execArgs.substring(winePos + 5).trim());
            } else {
                Log.w("Shortcut", "Exec line missing or has no \"wine \" prefix: "
                        + file.getName());
                this.path = "";
            }

            String customIconPath = getExtra("customIconPath");
            if (!customIconPath.isEmpty()) {
                iconFile = new File(customIconPath);
                if (iconFile.isFile()) {
                    icon = BitmapFactory.decodeFile(iconFile.getPath());
                }
            }

            this.name     = FileUtils.getBasename(file.getPath());
            this.icon     = icon;
            this.iconFile = iconFile;
            this.wmClass  = wmClass;

            this.customCoverArtPath = getExtra("customCoverArtPath");
            loadCoverArt();

            Container.checkObsoleteOrMissingProperties(extraData);
        }

        private void loadCoverArt() {
            if (customCoverArtPath != null && !customCoverArtPath.isEmpty()) {
                File customCoverArtFile = new File(customCoverArtPath);
                if (customCoverArtFile.isFile()) {
                    this.coverArt = BitmapFactory.decodeFile(customCoverArtFile.getPath());
                    return; // Exit if custom cover art is loaded
                }
            }

            File defaultCoverArtFile = new File(COVER_ART_DIR, this.name + ".png");
            if (defaultCoverArtFile.isFile()) {
                this.coverArt = BitmapFactory.decodeFile(defaultCoverArtFile.getPath());
            }
        }

        public Bitmap getCoverArt() {
            return coverArt;
        }

        public void setCoverArt(Bitmap coverArt) {
            this.coverArt = coverArt;
        }

        public String getCustomCoverArtPath() {
            return customCoverArtPath;
        }

        public void setCustomCoverArtPath(String customCoverArtPath) {
            this.customCoverArtPath = customCoverArtPath;
            putExtra("customCoverArtPath", customCoverArtPath); // Save the custom cover art path to extra data
            saveData(); // Save immediately to ensure persistence
            Log.d("Shortcut", "Set and saved custom cover art path: " + customCoverArtPath); // Add a log for debugging
        }

        public String getExtra(String name) {
            return getExtra(name, "");
        }

        public String getExtra(String name, String fallback) {
            try {
                return extraData.has(name) ? extraData.getString(name) : fallback;
            }
            catch (JSONException e) {
                return fallback;
            }
        }

        public void putExtra(String name, String value) {
            try {
                if (value != null) {
                    extraData.put(name, value);
                }
                else extraData.remove(name);
            }
            catch (JSONException e) {}
        }

        public void saveData() {
            String content = "[Desktop Entry]\n";
            for (String line : FileUtils.readLines(file)) {
                if (line.contains("[Extra Data]")) break;
                if (!line.contains("[Desktop Entry]") && !line.isEmpty()) content += line + "\n";
            }

            if (extraData.length() > 0) {
                content += "\n[Extra Data]\n";
                Iterator<String> keys = extraData.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    try {
                        content += key + "=" + extraData.getString(key) + "\n";
                    } catch (JSONException e) {}
                }
            }

            if (!file.getName().endsWith(".desktop")) {
                Log.e("Shortcut", "Incorrect file reference before saving: " + file.getPath());
                return; // Prevent saving to an incorrect file
            }

            FileUtils.writeString(file, content);
        }


        public void genUUID() {
            if (getExtra("uuid").equals("")) {
                putExtra("uuid", UUID.randomUUID().toString());
                saveData();
            }
        }

        public void saveCustomCoverArt(Bitmap coverArt) {
            try {
                File coverArtDir = new File(container.getRootDir(), COVER_ART_DIR); // Ensure the path is relative to the container's root directory
                if (!coverArtDir.exists()) {
                    boolean created = coverArtDir.mkdirs();
                    if (!created) {
                        Log.e("Shortcut", "Failed to create cover art directory: " + coverArtDir.getAbsolutePath());
                    }
                }


                File coverFile = new File(coverArtDir, this.name + ".png");
                if (FileUtils.saveBitmapToFile(coverArt, coverFile)) {
                    this.coverArt = coverArt; // Update the cover art
                    setCustomCoverArtPath(coverFile.getPath()); // Update the path and save data
                    Log.d("Shortcut", "Custom cover art saved at: " + coverFile.getPath());
                } else {
                    Log.e("Shortcut", "Failed to save custom cover art.");
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }


        public void removeCustomCoverArt() {
            if (customCoverArtPath != null && !customCoverArtPath.isEmpty()) {
                File customCoverArtFile = new File(customCoverArtPath);

                Log.d("Shortcut", "Removing custom cover art file at: " + customCoverArtPath);

                if (customCoverArtFile.exists() && customCoverArtFile.delete()) {
                    Log.d("Shortcut", "Custom cover art file deleted successfully.");
                } else {
                    Log.e("Shortcut", "Failed to delete custom cover art file or it doesn't exist.");
                }
            }

            this.customCoverArtPath = null;
            this.coverArt = null;

            putExtra("customCoverArtPath", null);
            saveData();

            Log.d("Shortcut", "Shortcut state saved after removing custom cover art. Current path: " + customCoverArtPath);
        }

        public boolean cloneToContainer(Container newContainer) {
            try {
                File newShortcutFile = new File(newContainer.getDesktopDir(), this.file.getName());

                ArrayList<String> lines = FileUtils.readLines(this.file);

                StringBuilder updatedContent = new StringBuilder();
                boolean containerIdFound = false;

                for (String line : lines) {
                    if (line.startsWith("container_id:")) {
                        updatedContent.append("container_id:").append(newContainer.id).append("\n");
                        containerIdFound = true;
                    } else {
                        updatedContent.append(line).append("\n");
                    }
                }

                if (!containerIdFound) {
                    updatedContent.append("container_id:").append(newContainer.id).append("\n");
                }

                FileUtils.writeString(newShortcutFile, updatedContent.toString());

                if (this.iconFile != null && this.iconFile.isFile()) {
                    File newIconFile = new File(newContainer.getIconsDir(64), this.iconFile.getName());
                    FileUtils.copy(this.iconFile, newIconFile);
                }

                return true;
            } catch (Exception e) {
                Log.e("Shortcut", "Failed to clone shortcut to new container", e);
                return false;
            }
        }

        public void setCustomIconPath(String path) {
            putExtra("customIconPath", path);
            saveData();

            if (path != null && !path.isEmpty()) {
                this.iconFile = new File(path);
                if (this.iconFile.exists()) {
                    this.icon = BitmapFactory.decodeFile(this.iconFile.getPath());
                }
            } else {
                this.iconFile = null;
                this.icon = null; // Or set to a default icon
            }
        }


        public int getContainerId() {
            return container.id;
        }
         
        public String getExecutable() {
            String exe = "";
            try {
                List<String> lines = Files.readAllLines(file.toPath());
                for (String line : lines) {
                    if (line.startsWith("Exec")) {
                        exe = line.substring(line.lastIndexOf("\\") + 1, line.length()).replaceAll("\\s+$", "");
                        break;
                    }
                }
            }
            catch (IOException e) {
                throw new RuntimeException(e);
            }
        
            return exe;
        }

        public boolean hasExtra(String name) {
            return this.extraData != null && this.extraData.has(name);
        }
    }
