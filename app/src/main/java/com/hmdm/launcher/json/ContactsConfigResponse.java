/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.json;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class ContactsConfigResponse extends ServerResponse {
    private ContactsConfig data;

    public ContactsConfigResponse() {}

    public ContactsConfig getData() { return data; }
    public void setData(ContactsConfig data) { this.data = data; }
}
