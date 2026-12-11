package org.esupportail.esupdssclient;

import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.Credentials;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.core5.http.HttpHost;
import org.esupportail.esupdssclient.api.AppConfig;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class GlobalConfigurerTest {
    @Test
    public void configuresHttpAndHttpsProxy() {
        AppConfig config = mock(AppConfig.class);
        when(config.getProxyServer()).thenReturn("proxy.example.org");
        when(config.getProxyPort()).thenReturn(8080);
        UserPreferences preferences = mock(UserPreferences.class);
        when(preferences.getProxyPort()).thenReturn(null);
        when(preferences.isProxyUseHttps()).thenReturn(null);
        when(preferences.isProxyAuthentication()).thenReturn(null);
        when(preferences.isUseSystemProxy()).thenReturn(null);
        GlobalConfigurer configurer = new GlobalConfigurer(config, preferences);
        HttpGet request = new HttpGet("https://example.org/document");
        configurer.setupProxy(request);
        assertEquals(new HttpHost("http", "proxy.example.org", 8080), request.getConfig().getProxy());

        when(config.isProxyUseHttps()).thenReturn(true);
        configurer.updateValues(config, preferences);
        configurer.setupProxy(request);
        assertEquals(new HttpHost("https", "proxy.example.org", 8080), request.getConfig().getProxy());
    }

    @Test
    public void credentialsAreScopedToProxyAndRespectAuthenticationSetting() {
        AppConfig config = mock(AppConfig.class);
        when(config.isProxyAuthentication()).thenReturn(true);
        when(config.getProxyUsername()).thenReturn("proxy-user");
        when(config.getProxyPassword()).thenReturn("proxy-password");
        UserPreferences preferences = mock(UserPreferences.class);
        when(preferences.getProxyPort()).thenReturn(null);
        when(preferences.isProxyUseHttps()).thenReturn(null);
        when(preferences.isProxyAuthentication()).thenReturn(null);
        when(preferences.isUseSystemProxy()).thenReturn(null);
        GlobalConfigurer configurer = new GlobalConfigurer(config, preferences);
        HttpHost proxy = new HttpHost("http", "proxy.example.org", 8080);
        var provider = configurer.getProxyCredentialsProvider(proxy);
        Credentials credentials = provider.getCredentials(new AuthScope(proxy), null);
        assertEquals("proxy-user", credentials.getUserPrincipal().getName());
        assertArrayEquals("proxy-password".toCharArray(), credentials.getPassword());
        assertNull(provider.getCredentials(new AuthScope(new HttpHost("http", "other.example.org", 8080)), null));

        when(config.isProxyAuthentication()).thenReturn(false);
        configurer.updateValues(config, preferences);
        assertNull(configurer.getProxyCredentialsProvider(proxy).getCredentials(new AuthScope(proxy), null));
    }

    @Test
    public void clearsProxyWhenConfigurationIsRemoved() {
        AppConfig config = mock(AppConfig.class);
        when(config.getProxyServer()).thenReturn("proxy.example.org");
        when(config.getProxyPort()).thenReturn(8080);
        UserPreferences preferences = mock(UserPreferences.class);
        when(preferences.getProxyPort()).thenReturn(null);
        when(preferences.isProxyUseHttps()).thenReturn(null);
        when(preferences.isProxyAuthentication()).thenReturn(null);
        when(preferences.isUseSystemProxy()).thenReturn(null);
        GlobalConfigurer configurer = new GlobalConfigurer(config, preferences);
        HttpGet request = new HttpGet("https://example.org/document");
        configurer.setupProxy(request);
        assertNotNull(request.getConfig().getProxy());
        when(config.getProxyServer()).thenReturn(null);
        configurer.updateValues(config, preferences);
        configurer.setupProxy(request);
        assertNull(request.getConfig().getProxy());
    }
}
