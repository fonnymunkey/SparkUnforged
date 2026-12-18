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

package me.lucko.spark.common.ws;

import me.lucko.spark.common.util.config.Configuration;

import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Set;

public final class TrustedKeyStore {
    private static final String TRUSTED_KEYS_OPTION = "trustedKeys";

    private final Configuration configuration;

    public TrustedKeyStore(Configuration configuration) {
        this.configuration = configuration;
    }

    synchronized boolean isTrusted(PublicKey key) {
        return this.configuration.getStringList(TRUSTED_KEYS_OPTION).contains(Base64.getEncoder().encodeToString(key.getEncoded()));
    }

    synchronized void trust(PublicKey key) {
        this.configuration.update(() -> {
            Set<String> keys = new LinkedHashSet<>(this.configuration.getStringList(TRUSTED_KEYS_OPTION));
            if (keys.add(Base64.getEncoder().encodeToString(key.getEncoded()))) {
                this.configuration.setStringList(TRUSTED_KEYS_OPTION, new ArrayList<>(keys));
            }
        });
    }
}