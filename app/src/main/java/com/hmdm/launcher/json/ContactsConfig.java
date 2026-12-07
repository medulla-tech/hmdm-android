/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.json;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class ContactsConfig {
    private String url;
    private String login;
    private String password;
    private Boolean wipeContacts;

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }

    public String getLogin() { return login; }
    public void setLogin(String login) { this.login = login; }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }

    public Boolean getWipeContacts() { return wipeContacts; }
    public void setWipeContacts(Boolean wipeContacts) { this.wipeContacts = wipeContacts; }
}
