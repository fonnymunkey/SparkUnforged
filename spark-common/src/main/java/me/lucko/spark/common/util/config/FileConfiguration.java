/*
 * This file is part of spark.
 *
 *  Copyright (c) lucko (Luck) <luck@lucko.me>
 *  Copyright (c) contributors
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package me.lucko.spark.common.util.config;

import com.google.common.collect.MapMaker;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import me.lucko.spark.common.util.log.SparkStaticLogger;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;
import java.util.logging.Level;

public class FileConfiguration implements Configuration {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
    private static final ConcurrentMap<Path, SharedFile> FILES = new MapMaker().weakValues().makeMap();

    private static final class SharedFile {
        private JsonObject root = new JsonObject();
    }

    private final Path file;
    private final SharedFile shared;
    private final Map<String, JsonElement> changes = new LinkedHashMap<>();
    private boolean saveBlocked;

    public FileConfiguration(Path file) {
        this.file = file.toAbsolutePath();
        this.shared = FILES.computeIfAbsent(fileKey(this.file), path -> new SharedFile());
        load();
    }

    private static Path fileKey(Path file) {
        try {
            return file.toFile().getCanonicalFile().toPath();
        } catch (IOException | SecurityException | UnsupportedOperationException e) {
            return file.normalize();
        }
    }

    @Override
    public void load() {
        synchronized (this.shared) {
            if (refresh()) {
                this.changes.clear();
            }
        }
    }

    private boolean refresh() {
        try {
            if (Files.notExists(this.file, LinkOption.NOFOLLOW_LINKS)) {
                this.shared.root = new JsonObject();
                this.shared.root.addProperty("_header", "spark configuration file - https://spark.lucko.me/docs/Configuration");
            } else {
                this.shared.root = readConfig();
            }
            this.saveBlocked = false;
            return true;
        } catch (IOException | JsonParseException | NumberFormatException | SecurityException e) {
            this.saveBlocked = true;
            SparkStaticLogger.log(Level.WARNING, "Cannot read " + this.file + ". Changes will not be saved until the configuration loads successfully.", e);
            return false;
        }
    }

    private JsonObject readConfig() throws IOException {
        try (JsonReader reader = new JsonReader(Files.newBufferedReader(this.file, StandardCharsets.UTF_8))) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw new IOException("Expected a JSON object");
            }
            JsonObject config = GSON.getAdapter(JsonElement.class).read(reader).getAsJsonObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IOException("Unexpected content after the configuration object");
            }
            return config;
        }
    }

    @Override
    public void save() {
        synchronized (this.shared) {
            if (!this.saveBlocked && refresh() && writeChanges()) {
                this.changes.clear();
            }
        }
    }

    @Override
    public void update(Runnable change) {
        synchronized (this.shared) {
            boolean writable = !this.saveBlocked && refresh();
            change.run();
            if (writable && !this.changes.isEmpty()) {
                writeChanges();
                this.changes.clear();
            }
        }
    }

    private boolean writeChanges() {
        this.changes.forEach((path, value) -> {
            if (value == null) {
                this.shared.root.remove(path);
            } else {
                this.shared.root.add(path, value);
            }
        });

        Path temp = null;
        try {
            Path target = Files.isSymbolicLink(this.file) ? this.file.toRealPath() : this.file;
            Files.createDirectories(target.getParent());
            PosixFileAttributes attributes = null;
            if (Files.exists(target)) {
                if (!Files.isWritable(target)) {
                    throw new IOException("Configuration is read-only");
                }
                PosixFileAttributeView view = Files.getFileAttributeView(target, PosixFileAttributeView.class);
                if (view != null) {
                    attributes = view.readAttributes();
                }
            }
            temp = Files.createTempFile(target.getParent(), target.getFileName() + ".", ".tmp");
            try (BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                GSON.toJson(this.shared.root, writer);
            }
            if (attributes != null) {
                PosixFileAttributeView view = Files.getFileAttributeView(temp, PosixFileAttributeView.class);
                PosixFileAttributes current = view.readAttributes();
                if (!current.group().equals(attributes.group())) {
                    view.setGroup(attributes.group());
                }
                if (!current.owner().equals(attributes.owner())) {
                    view.setOwner(attributes.owner());
                }
                view.setPermissions(attributes.permissions());
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException | JsonParseException | SecurityException e) {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException | SecurityException cleanupError) {
                    e.addSuppressed(cleanupError);
                }
            }
            SparkStaticLogger.log(Level.WARNING, "Cannot save " + this.file + ". The original file was not replaced.", e);
            return false;
        }
    }

    private JsonElement get(String path) {
        synchronized (this.shared) {
            return this.changes.getOrDefault(path, this.shared.root.get(path));
        }
    }

    private void set(String path, JsonElement value) {
        synchronized (this.shared) {
            this.changes.put(path, value);
        }
    }

    @Override
    public String getString(String path, String def) {
        JsonElement el = get(path);
        if (el == null || !el.isJsonPrimitive()) {
            return def;
        }

        return el.getAsJsonPrimitive().getAsString();
    }

    @Override
    public boolean getBoolean(String path, boolean def) {
        JsonElement el = get(path);
        if (el == null || !el.isJsonPrimitive()) {
            return def;
        }

        JsonPrimitive val = el.getAsJsonPrimitive();
        return val.isBoolean() ? val.getAsBoolean() : def;
    }

    @Override
    public int getInteger(String path, int def) {
        JsonElement el = get(path);
        if (el == null || !el.isJsonPrimitive()) {
            return def;
        }

        JsonPrimitive val = el.getAsJsonPrimitive();
        return val.isNumber() ? val.getAsInt() : def;
    }

    @Override
    public List<String> getStringList(String path) {
        JsonElement el = get(path);
        if (el == null || !el.isJsonArray()) {
            return Collections.emptyList();
        }

        List<String> list = new ArrayList<>();
        for (JsonElement child : el.getAsJsonArray()) {
            if (child.isJsonPrimitive()) {
                list.add(child.getAsJsonPrimitive().getAsString());
            }
        }
        return list;
    }

    @Override
    public void setString(String path, String value) {
        set(path, new JsonPrimitive(value));
    }

    @Override
    public void setBoolean(String path, boolean value) {
        set(path, new JsonPrimitive(value));
    }

    @Override
    public void setInteger(String path, int value) {
        set(path, new JsonPrimitive(value));
    }

    @Override
    public void setStringList(String path, List<String> value) {
        JsonArray array = new JsonArray();
        for (String str : value) {
            array.add(str);
        }
        set(path, array);
    }

    @Override
    public boolean contains(String path) {
        return get(path) != null;
    }

    @Override
    public void remove(String path) {
        set(path, null);
    }

    private void saveDefault(String path, JsonPrimitive value) {
        update(() -> {
            if (!contains(path)) {
                set(path, value);
            }
        });
    }

    @Override
    public String getOrSaveString(String path, String def) {
        if (!contains(path)) {
            saveDefault(path, new JsonPrimitive(def));
        }
        return getString(path, def);
    }

    @Override
    public boolean getOrSaveBoolean(String path, boolean def) {
        if (!contains(path)) {
            saveDefault(path, new JsonPrimitive(def));
        }
        return getBoolean(path, def);
    }

    @Override
    public int getOrSaveInteger(String path, int def) {
        if (!contains(path)) {
            saveDefault(path, new JsonPrimitive(def));
        }
        return getInteger(path, def);
    }
}