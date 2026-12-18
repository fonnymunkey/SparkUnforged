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

/*
 * Modified on 8/9/2023 by fonnymunkey under GNU GPLv3 for 1.12.2 backport
 */

package me.lucko.spark.forge;

import me.lucko.spark.common.sampler.source.ClassSourceLookup;
import net.minecraftforge.fml.common.ModContainer;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class ForgeClassSourceLookup extends ClassSourceLookup.ByCodeSource {
    private final Map<Path, String> sources = new HashMap<>();

    public ForgeClassSourceLookup(Iterable<? extends ModContainer> mods) {
        for (ModContainer mod : mods) {
            File source = mod.getSource();
            if (source == null) {
                continue;
            }
            Path path = source.toPath().toAbsolutePath().normalize();
            String id = mod.getModId().toLowerCase(Locale.ROOT);
            this.sources.merge(path, id, (first, second) -> first.equals(second) ? first : "");
        }
        this.sources.values().removeIf(id -> id.isEmpty() || id.equals("minecraft") || id.equals("forge") || id.equals("fml") || id.equals("mcp"));
    }

    @Override
    public String identify(Class<?> clazz) throws URISyntaxException, MalformedURLException {
        String name = clazz.getName();
        if (name.startsWith("net.minecraft.") || name.startsWith("net.minecraftforge.")) {
            return null;
        }
        return super.identify(clazz);
    }

    @Override
    public String identifyFile(Path path) {
        return this.sources.get(path);
    }
}