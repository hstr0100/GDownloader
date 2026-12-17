/*
 * Copyright (C) 2024 hstr0100
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package net.brlns.gdownloader.settings.enums;

import java.util.Locale;
import lombok.Getter;

/**
 * @author Gabriel / hstr0100 / vertx010
 */
@Getter
public enum LanguageEnum implements ISettingsEnum {
    ENGLISH(Locale.ENGLISH),
    BRAZIL_PORTUGUESE(Locale.of("pt", "BR")),
    MEXICAN_SPANISH(Locale.of("es", "MX")),
    SIMPLIFIED_CHINESE(Locale.of("zh", "CN")),
    KOREAN(Locale.of("ko", "KR"));

    private final Locale locale;

    private LanguageEnum(Locale localeIn) {
        locale = localeIn;
    }

    @Override
    public String getTranslationKey() {
        return "";
    }

    @Override
    public String getDisplayName() {
        return locale.getDisplayName(Locale.getDefault(Locale.Category.DISPLAY));
    }

    public static LanguageEnum getLanguageEnumForLocale(Locale locale) {
        for (LanguageEnum languageEnum : LanguageEnum.values()) {
            if (languageEnum.getLocale().equals(locale)) {
                return languageEnum;
            }
        }

        return LanguageEnum.ENGLISH;
    }
}
