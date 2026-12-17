/**
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package com.ibm.websphere.samples.daytrader.web.oidc;

import java.io.IOException;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.ibm.websphere.samples.daytrader.util.Log;

/**
 * Starts ({@code /oidc/login}) and completes ({@code /oidc/callback}) the
 * OpenID Connect authorization code flow, then hands the authenticated user
 * to the DayTrader home page.
 */
@WebServlet(name = "OidcServlet", urlPatterns = { "/oidc/login", OidcAuthentication.CALLBACK_PATH })
public class OidcServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {
        OidcAuthentication oidc = OidcAuthentication.getInstance();
        if (!OidcAuthentication.CALLBACK_PATH.equals(req.getServletPath())) {
            resp.sendRedirect(oidc.startLogin(req).toString());
            return;
        }
        try {
            oidc.completeLogin(req);
        } catch (OidcAuthenticationException e) {
            Log.error(e, "OidcServlet: OpenID Connect login failed");
            resp.sendError(HttpServletResponse.SC_UNAUTHORIZED, "OpenID Connect login failed");
            return;
        }
        resp.sendRedirect(req.getContextPath() + "/app?action=login");
    }
}
