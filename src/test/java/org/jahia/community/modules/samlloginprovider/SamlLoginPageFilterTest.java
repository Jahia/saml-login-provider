package org.jahia.community.modules.samlloginprovider;

import org.jahia.utils.i18n.ResourceBundles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.servlet.FilterChain;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Locale;
import java.util.ResourceBundle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SamlLoginPageFilterTest {

    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpServletResponse response;

    @Mock
    private FilterChain chain;

    private SamlLoginPageFilter filter;

    @BeforeEach
    void setUp() throws IOException {
        filter = new SamlLoginPageFilter();
        // loads saml-login-page/login.html from the (real) bundle resources on the test classpath
        filter.activate();
        // By default the request host belongs to a site offering the SAML login
        lenient().when(request.getServerName()).thenReturn("www.mysite.example.com");
        filter.setSiteResolver(resolverWhere("www.mysite.example.com", "mysite", false));
        filter.setSamlSetup(key -> true);
    }

    @Test
    void activate_loadsTemplateAndConfiguresFilterMetadata() throws IOException {
        // Arrange
        SamlLoginPageFilter freshFilter = new SamlLoginPageFilter();

        // Act / Assert: activation must not throw and must configure the filter as documented
        freshFilter.activate();
        assertThat(freshFilter.isMatchAllUrls()).isFalse();
        assertThat(freshFilter.getUrlPatterns()).containsExactly(SamlLoginUrlProvider.CHOICE_LOGIN_PATH);
        assertThat(freshFilter.getFilterName()).isEqualTo("SamlLoginPageFilter");
        assertThat(freshFilter.getOrder()).isEqualTo(-5.5f);
    }

    @Test
    void init_and_destroy_areNoOpsAndNeverThrow() {
        // Act / Assert: both are documented no-ops (template is loaded once at @Activate)
        assertThatCode(() -> filter.init((javax.servlet.FilterConfig) null)).doesNotThrowAnyException();
        assertThatCode(() -> filter.destroy()).doesNotThrowAnyException();
    }

    @Test
    void doFilter_getMethod_returns200WithRenderedTemplateAndSecurityHeaders() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("/mySite", Locale.ENGLISH);
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        verify(response, never()).sendError(anyInt());
        verify(response).setContentType("text/html;charset=UTF-8");
        verify(response).setHeader("Cache-Control", "no-store");
        verify(response).setHeader("X-Frame-Options", "DENY");
        verify(response).setHeader("X-Content-Type-Options", "nosniff");
        verify(response).setHeader(eq("Content-Security-Policy"), contains("default-src 'none'"));
        String rendered = body.toString();
        assertThat(rendered)
                .contains("<html lang=\"en\">")
                .contains("action=\"/mySite/cms/login\"")
                .contains("action=\"/mySite/home.connect.saml\"")
                .doesNotContain("__");
    }

    @Test
    void doFilter_nonGetMethod_returns405AndNeverRenders() throws Exception {
        // Arrange
        when(request.getMethod()).thenReturn("POST");

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        verify(response).sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
        verify(response, never()).getWriter();
        verify(response, never()).setContentType(anyString());
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void doFilter_validRelativeRedirect_isRenderedInHiddenFields() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getParameter("redirect")).thenReturn("/some/path?x=1");
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(body.toString()).contains("name=\"redirect\" value=\"/some/path?x=1\"");
    }

    @Test
    void doFilter_googleForm_returnsThroughTheLoginHop_credentialsFormDoesNot() throws Exception {
        // A SAML login completes on the first request after the callback; on a Shiro-guarded target
        // (/tools) core fails it, so the Google form returns through /saml-login-return first. The
        // credentials form logs in within /cms/login itself and needs no hop.
        StringWriter body = new StringWriter();
        givenBasicGetRequest("/ctx", Locale.ENGLISH);
        when(request.getParameter("redirect")).thenReturn("/ctx/tools");
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        filter.doFilter(request, response, chain);

        String page = body.toString();
        assertThat(googleForm(page)).contains(
                "name=\"redirect\" value=\"/ctx/saml-login-return?redirect=%2Fctx%2Ftools\"");
        assertThat(page.substring(page.indexOf("<form id=\"loginForm\""), page.indexOf("<form id=\"googleLoginForm\"")))
                .contains("name=\"redirect\" value=\"/ctx/tools\"");
    }

    @Test
    void doFilter_noRedirect_googleFormLeavesItToTheValvesPostLoginPath() throws Exception {
        // An empty hop would send the visitor home instead of the connector's postLoginPath
        StringWriter body = new StringWriter();
        givenBasicGetRequest("/ctx", Locale.ENGLISH);
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        filter.doFilter(request, response, chain);

        assertThat(googleForm(body.toString())).doesNotContain("name=\"redirect\"").doesNotContain("saml-login-return");
    }

    @Test
    void doFilter_absoluteRedirect_isRejectedAndOmitted() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getParameter("redirect")).thenReturn("https://evil.example.com/phish");
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(body.toString()).doesNotContain("name=\"redirect\"");
        assertThat(body.toString()).doesNotContain("evil.example.com");
    }

    @Test
    void doFilter_protocolRelativeRedirect_isRejectedAndOmitted() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getParameter("redirect")).thenReturn("//evil.example.com/phish");
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(body.toString()).doesNotContain("name=\"redirect\"");
        assertThat(body.toString()).doesNotContain("evil.example.com");
    }

    @ParameterizedTest(name = "redirect [{0}] is rejected")
    @ValueSource(strings = {"/foo\nbar", "/foo:bar", "/foo\\bar"})
    void doFilter_redirectWithControlCharColonOrBackslash_isRejectedAndOmitted(String redirect) throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getParameter("redirect")).thenReturn(redirect);
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(body.toString()).doesNotContain("name=\"redirect\"");
    }

    @Test
    void doFilter_redirectContainingMarkupAndQuote_isHtmlEscapedNotRaw() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        // relative, no colon/backslash/control char -> passes safeRelativeRedirect, then must be escaped
        when(request.getParameter("redirect")).thenReturn("/page?x=<script>\"</script>&y='z'");
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        String rendered = body.toString();
        assertThat(rendered)
                .doesNotContain("<script>")
                .contains("&lt;script&gt;&quot;&lt;/script&gt;&amp;y=&#39;z&#39;");
    }

    @Test
    void doFilter_invalidSiteParameter_isOmittedFromOutput() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getParameter("site")).thenReturn("<script>alert(1)</script>");
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(body.toString()).doesNotContain("name=\"site\"");
        assertThat(body.toString()).doesNotContain("<script>");
    }

    @Test
    void doFilter_validSiteParameter_isRenderedAsHiddenField() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getParameter("site")).thenReturn("mySite-2");
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(body.toString()).contains("name=\"site\" value=\"mySite-2\"");
    }

    @Test
    void doFilter_loginErrorParameter_isNeverEchoedRaw() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getParameter("loginError")).thenReturn("<injected>");
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(body.toString()).doesNotContain("<injected>");
        assertThat(body.toString()).contains("id=\"login-error\" class=\"login-error\" role=\"alert\"");
    }

    @Test
    void doFilter_loginErrorPresent_flagsCredentialFieldsAsInvalidAndDescribedByError() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getParameter("loginError")).thenReturn("some_unknown_code");
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        String rendered = body.toString();
        assertThat(rendered)
                .contains("id=\"username\" maxlength=\"250\" required autocomplete=\"username\""
                        + " aria-invalid=\"true\" aria-describedby=\"login-error\"")
                .contains("id=\"password\" maxlength=\"250\" required autocomplete=\"current-password\""
                        + " aria-invalid=\"true\" aria-describedby=\"login-error\"");
    }

    @Test
    void doFilter_loginErrorCodes_mapToDistinctMessageKeys() throws Exception {
        // Arrange: stub the internal resource bundle so each key echoes its own name,
        // proving the loginError code selects the expected message key.
        ResourceBundle echoingBundle = new java.util.ListResourceBundle() {
            @Override
            protected Object[][] getContents() {
                return new Object[][]{
                        {"message.accountLocked", "[message.accountLocked]"},
                        {"message.loggedInUsersLimitReached", "[message.loggedInUsersLimitReached]"},
                        {"message.invalidUsernamePassword", "[message.invalidUsernamePassword]"},
                        {"label.login", "Login"},
                        {"label.loginErrorTitle", "Login error"},
                        {"label.username", "Username"},
                        {"label.password", "Password"},
                        {"label.rememberme", "Remember me"},
                        {"label.or", "or"},
                        {"label.samlLogin", "Sign in with Google"},
                };
            }
        };

        try (MockedStatic<ResourceBundles> resourceBundles = mockStatic(ResourceBundles.class)) {
            resourceBundles.when(() -> ResourceBundles.get(eq("JahiaInternalResources"), any(Locale.class)))
                    .thenReturn(echoingBundle);

            assertLoginErrorMapsToMessage("account_locked", "[message.accountLocked]");
            assertLoginErrorMapsToMessage("logged_in_users_limit_reached", "[message.loggedInUsersLimitReached]");
            assertLoginErrorMapsToMessage("some_unknown_code", "[message.invalidUsernamePassword]");
        }
    }

    @Test
    void doFilter_hostOfNoSite_googleFormNamesSystemsite() throws Exception {
        // Arrange: the valve resolves a site from the host or from siteKey; a host of no site needs siteKey
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getServerName()).thenReturn("edit.example.com");
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        filter.setSiteResolver(resolverWhere("edit.example.com", null, true));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(googleForm(body.toString())).contains("name=\"siteKey\" value=\"systemsite\"");
    }

    @Test
    void doFilter_hostOfASite_googleFormLeavesTheSiteToTheValve() throws Exception {
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getServerName()).thenReturn("digitall.example.com");
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        filter.setSiteResolver(resolverWhere("digitall.example.com", "digitall", false));

        filter.doFilter(request, response, chain);

        assertThat(googleForm(body.toString())).doesNotContain("siteKey");
    }

    @Test
    void doFilter_noSiteResolver_leavesTheRequestToJahia() throws Exception {
        SamlLoginPageFilter unwired = new SamlLoginPageFilter();
        unwired.activate();

        unwired.doFilter(request, response, chain);

        assertLeftToJahia();
    }

    @Test
    void doFilter_resolverFailure_leavesTheRequestToJahia() throws Exception {
        // Arrange
        when(request.getServerName()).thenReturn("edit.example.com");
        SiteResolver failing = org.mockito.Mockito.mock(SiteResolver.class);
        when(failing.siteKeyFor("edit.example.com")).thenThrow(new IllegalStateException("boom"));
        filter.setSiteResolver(failing);

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertLeftToJahia();
    }

    @Test
    void doFilter_siteWithoutTheModule_leavesTheRequestToJahia() throws Exception {
        when(request.getServerName()).thenReturn("www.other.example.com");
        filter.setSiteResolver(resolverWhere("www.other.example.com", "other", false, false));

        filter.doFilter(request, response, chain);

        assertLeftToJahia();
    }

    @Test
    void doFilter_hostOfNoSite_systemsiteWithoutTheModule_leavesTheRequestToJahia() throws Exception {
        when(request.getServerName()).thenReturn("edit.example.com");
        filter.setSiteResolver(resolverWhere("edit.example.com", null, true, false));

        filter.doFilter(request, response, chain);

        assertLeftToJahia();
    }

    @Test
    void doFilter_siteWithoutSamlSetUp_leavesTheRequestToJahia() throws Exception {
        filter.setSamlSetup(key -> false);

        filter.doFilter(request, response, chain);

        assertLeftToJahia();
    }

    @Test
    void doFilter_postOnASiteWithoutTheModule_leavesTheRequestToJahia() throws Exception {
        lenient().when(request.getMethod()).thenReturn("POST");
        filter.setSiteResolver(resolverWhere("www.mysite.example.com", "mysite", false, false));

        filter.doFilter(request, response, chain);

        assertLeftToJahia();
    }

    @Test
    void doFilter_servesThePageOnlyForTheSiteOfferingSaml() throws Exception {
        // Arrange: the module is enabled on mysite only
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        SiteResolver resolver = org.mockito.Mockito.mock(SiteResolver.class);
        lenient().when(resolver.siteKeyFor("www.mysite.example.com")).thenReturn("mysite");
        lenient().when(resolver.siteKeyFor("www.other.example.com")).thenReturn("other");
        lenient().when(resolver.isModuleEnabled("mysite")).thenReturn(true);
        filter.setSiteResolver(resolver);

        // Act
        filter.doFilter(request, response, chain);
        when(request.getServerName()).thenReturn("www.other.example.com");
        filter.doFilter(request, response, chain);

        // Assert: one page written, the other request continued down the chain
        assertThat(body.toString()).contains("action=\"/home.connect.saml\"");
        verify(response).setContentType("text/html;charset=UTF-8");
        verify(chain).doFilter(request, response);
    }

    @Test
    void doFilter_everyNameOfTheSiteOfferingSaml_servesThePageWithTheSitesLabel() throws Exception {
        // Arrange: digitall answers on its server name and on an alias, has the module and SAML set up
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        SiteResolver resolver = org.mockito.Mockito.mock(SiteResolver.class);
        when(resolver.siteKeyFor("digitall.example.com")).thenReturn("digitall");
        when(resolver.siteKeyFor("www.digitall.example.com")).thenReturn("digitall");
        when(resolver.isModuleEnabled("digitall")).thenReturn(true);
        filter.setSiteResolver(resolver);
        filter.setSamlSetup("digitall"::equals);
        filter.setSiteHostsStore(storeWithLabel("digitall", "Sign in with Acme SSO"));

        // Act
        for (String host : new String[]{"digitall.example.com", "www.digitall.example.com"}) {
            when(request.getServerName()).thenReturn(host);
            filter.doFilter(request, response, chain);
        }

        // Assert: both requests get the page, with the site's button text
        verify(chain, never()).doFilter(request, response);
        String page = body.toString();
        assertThat(page.split("<form id=\"googleLoginForm\"", -1)).hasSize(3);
        assertThat(googleForm(page)).contains(">Sign in with Acme SSO</button>").doesNotContain("siteKey");
    }

    @Test
    void doFilter_samlSetUpAfterAnEarlierRequest_servesThePageFromTheNextRequest() throws Exception {
        // Arrange: the site has the module and a button text, its SAML connector comes later
        java.util.concurrent.atomic.AtomicBoolean samlSetUp = new java.util.concurrent.atomic.AtomicBoolean();
        filter.setSamlSetup(key -> samlSetUp.get());
        filter.setSiteHostsStore(storeWithLabel("mysite", "Sign in with Acme SSO"));
        StringWriter body = new StringWriter();
        lenient().when(request.getMethod()).thenReturn("GET");
        lenient().when(request.getContextPath()).thenReturn("");
        lenient().when(request.getLocale()).thenReturn(Locale.ENGLISH);
        lenient().when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);
        samlSetUp.set(true);
        filter.doFilter(request, response, chain);

        // Assert: the first request continued to Jahia, the second got the page
        verify(chain).doFilter(request, response);
        verify(response).setContentType("text/html;charset=UTF-8");
        assertThat(googleForm(body.toString())).contains(">Sign in with Acme SSO</button>");
    }

    private void assertLeftToJahia() throws Exception {
        verify(chain).doFilter(request, response);
        verify(response, never()).sendError(anyInt());
        verify(response, never()).getWriter();
        verify(response, never()).setContentType(anyString());
    }

    @Test
    void doFilter_siteWithAButtonLabel_showsIt_htmlEscaped() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getServerName()).thenReturn("digitall.example.com");
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        filter.setSiteResolver(resolverWhere("digitall.example.com", "digitall", false));
        filter.setSiteHostsStore(storeWithLabel("digitall", "Sign in with <b>Acme</b> SSO"));

        // Act
        filter.doFilter(request, response, chain);

        // Assert: the button and the form's accessible name
        String google = googleForm(body.toString());
        assertThat(google).contains(">Sign in with &lt;b&gt;Acme&lt;/b&gt; SSO</button>")
                .contains("aria-label=\"Sign in with &lt;b&gt;Acme&lt;/b&gt; SSO\"")
                .doesNotContain("<b>");
    }

    @Test
    void doFilter_labelWithQuotesAndTokens_isRenderedLiterally() throws Exception {
        // Quotes stay inside the aria-label attribute; token or replacement syntax is never expanded
        StringWriter body = new StringWriter();
        givenBasicGetRequest("/ctx", Locale.ENGLISH);
        when(request.getServerName()).thenReturn("digitall.example.com");
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        filter.setSiteResolver(resolverWhere("digitall.example.com", "digitall", false));
        filter.setSiteHostsStore(storeWithLabel("digitall", "Say \"hi\" & 'bye' __CTX__ $1"));

        filter.doFilter(request, response, chain);

        assertThat(googleForm(body.toString()))
                .contains("aria-label=\"Say &quot;hi&quot; &amp; &#39;bye&#39; __CTX__ $1\"")
                .contains(">Say &quot;hi&quot; &amp; &#39;bye&#39; __CTX__ $1</button>");
    }

    @Test
    void doFilter_hostSharedBySeveralSites_leavesTheRequestToJahia() throws Exception {
        // No single site governs a shared host, so no site's login settings apply to it
        when(request.getServerName()).thenReturn("localhost");
        filter.setSiteResolver(resolverWhere("localhost", null, false));
        filter.setSiteHostsStore(storeWithLabel(LoginSite.SYSTEMSITE, "Systemsite only"));

        filter.doFilter(request, response, chain);

        assertLeftToJahia();
    }

    @Test
    void doFilter_hostOfNoSite_showsSystemsitesLabel() throws Exception {
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getServerName()).thenReturn("edit.example.com");
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        filter.setSiteResolver(resolverWhere("edit.example.com", null, true));
        filter.setSiteHostsStore(storeWithLabel(LoginSite.SYSTEMSITE, "Editors: sign in with SSO"));

        filter.doFilter(request, response, chain);

        assertThat(googleForm(body.toString())).contains(">Editors: sign in with SSO</button>");
    }

    @Test
    void doFilter_siteWithoutALabel_showsTheDefault() throws Exception {
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getServerName()).thenReturn("digitall.example.com");
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        filter.setSiteResolver(resolverWhere("digitall.example.com", "digitall", false));
        filter.setSiteHostsStore(storeWithLabel("other", "Not this one"));

        filter.doFilter(request, response, chain);

        assertThat(googleForm(body.toString())).contains(">Sign in with Google</button>");
    }

    @Test
    void doFilter_storeFailure_showsTheDefault() throws Exception {
        // A label must never break the login page
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getServerName()).thenReturn("digitall.example.com");
        when(response.getWriter()).thenReturn(new PrintWriter(body));
        filter.setSiteResolver(resolverWhere("digitall.example.com", "digitall", false));
        SiteHostsStore failing = org.mockito.Mockito.mock(SiteHostsStore.class);
        when(failing.buttonLabel("digitall")).thenThrow(new IllegalStateException("boom"));
        filter.setSiteHostsStore(failing);

        filter.doFilter(request, response, chain);

        assertThat(googleForm(body.toString())).contains(">Sign in with Google</button>");
    }

    private static SiteHostsStore storeWithLabel(String siteKey, String label) {
        return new SiteHostsStore() {
            @Override
            public java.util.List<String> hosts(String key) {
                return java.util.List.of();
            }

            @Override
            public String buttonLabel(String key) {
                return siteKey.equals(key) ? label : "";
            }

            @Override
            public void save(String key, java.util.List<String> hosts, String buttonLabel) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static String googleForm(String page) {
        int start = page.indexOf("<form id=\"googleLoginForm\"");
        return page.substring(start, page.indexOf("</form>", start));
    }

    private static SiteResolver resolverWhere(String host, String siteKey, boolean unclaimed) {
        return resolverWhere(host, siteKey, unclaimed, true);
    }

    private static SiteResolver resolverWhere(String host, String siteKey, boolean unclaimed, boolean moduleEnabled) {
        return new SiteResolver() {
            @Override
            public String siteKeyFor(String serverName) {
                return host.equals(serverName) ? siteKey : null;
            }

            @Override
            public boolean isUnclaimed(String serverName) {
                return host.equals(serverName) && unclaimed;
            }

            @Override
            public boolean isModuleEnabled(String key) {
                return moduleEnabled;
            }

            @Override
            public java.util.Set<String> sitesClaiming(String serverName) {
                return java.util.Set.of();
            }

            @Override
            public java.util.Set<String> serverNamesOf(String key) {
                return java.util.Set.of();
            }
        };
    }

    private void assertLoginErrorMapsToMessage(String loginErrorCode, String expectedMessage) throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(request.getParameter("loginError")).thenReturn(loginErrorCode);
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(body.toString()).contains(expectedMessage);
    }

    @Test
    void doFilter_noLoginError_rendersNoErrorBlock() throws Exception {
        // Arrange
        StringWriter body = new StringWriter();
        givenBasicGetRequest("", Locale.ENGLISH);
        when(response.getWriter()).thenReturn(new PrintWriter(body));

        // Act
        filter.doFilter(request, response, chain);

        // Assert
        assertThat(body.toString()).doesNotContain("login-error");
        assertThat(body.toString()).doesNotContain("aria-invalid");
        assertThat(body.toString()).doesNotContain("aria-describedby=\"login-error\"");
    }

    private void givenBasicGetRequest(String contextPath, Locale locale) {
        when(request.getMethod()).thenReturn("GET");
        when(request.getContextPath()).thenReturn(contextPath);
        when(request.getLocale()).thenReturn(locale);
        // Stub every request parameter renderPage() reads to null by default (strict stubs
        // reject an unstubbed getParameter(...) once another argument of the same method
        // has been stubbed); individual tests override the one they care about afterwards.
        when(request.getParameter("redirect")).thenReturn(null);
        when(request.getParameter("loginError")).thenReturn(null);
        when(request.getParameter("site")).thenReturn(null);
    }
}
