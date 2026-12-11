/**
 * © Nowina Solutions, 2015-2015
 *
 * Concédée sous licence EUPL, version 1.1 ou – dès leur approbation par la Commission européenne - versions ultérieures de l’EUPL (la «Licence»).
 * Vous ne pouvez utiliser la présente œuvre que conformément à la Licence.
 * Vous pouvez obtenir une copie de la Licence à l’adresse suivante:
 *
 * http://ec.europa.eu/idabc/eupl5
 *
 * Sauf obligation légale ou contractuelle écrite, le logiciel distribué sous la Licence est distribué «en l’état»,
 * SANS GARANTIES OU CONDITIONS QUELLES QU’ELLES SOIENT, expresses ou implicites.
 * Consultez la Licence pour les autorisations et les restrictions linguistiques spécifiques relevant de la Licence.
 */
package org.esupportail.esupdssclient;

import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.auth.CredentialsProvider;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.esupportail.esupdssclient.api.AppConfig;
import org.esupportail.esupdssclient.api.EnvironmentInfo;
import org.esupportail.esupdssclient.api.OS;
import org.esupportail.esupdssclient.web.WebUtilities;
import org.esupportail.esupdssclient.windows.WindowsRegistry;

/**
 * Configurer for the HTTP proxy that takes into account properties and user preferences.
 *
 * @author Jean Lepropre (jean.lepropre@nowina.lu)
 */
public class GlobalConfigurer {
	
	private static final boolean isWindows;
	private String driver;
	private String certId;
	private boolean useSystemProxy;
	private String proxyServer;
	private Integer proxyPort;
	private boolean proxyAuthentication;
	private String proxyUsername;
	private String proxyPassword;
	private boolean proxyUseHttps;
	
	static {
		isWindows = EnvironmentInfo.buildFromSystemProperties(System.getProperties()).getOs().equals(OS.WINDOWS);
	}
	
	public GlobalConfigurer(final AppConfig config, final UserPreferences preferences) {
		updateValues(config, preferences);
	}
	
	public void updateValues(final AppConfig config, final UserPreferences preferences) {
		driver = (preferences.getDriver() != null) ? preferences.getDriver() : config.getDriver();
		certId = (preferences.getCertId() != null) ? preferences.getCertId() : config.getCertId();
		useSystemProxy = (preferences.isUseSystemProxy() != null) ? preferences.isUseSystemProxy() : config.isUseSystemProxy();
		proxyServer = (preferences.getProxyServer() != null) ? preferences.getProxyServer() : config.getProxyServer();
		proxyPort = (preferences.getProxyPort() != null) ? preferences.getProxyPort() : config.getProxyPort();
		proxyUseHttps = (preferences.isProxyUseHttps() != null) ? preferences.isProxyUseHttps() : config.isProxyUseHttps();
		proxyAuthentication = (preferences.isProxyAuthentication() != null) ? preferences.isProxyAuthentication() : config.isProxyAuthentication();
		proxyUsername = (preferences.getProxyUsername() != null) ? preferences.getProxyUsername() : config.getProxyUsername();
		proxyPassword = (preferences.getProxyPassword() != null) ? preferences.getProxyPassword() : config.getProxyPassword();
	}

	public String getDriver() {
		return driver;
	}

	public String getCertId() {
		return certId;
	}

	public boolean isUseSystemProxy() {
		return useSystemProxy;
	}

	public String getProxyServer() {
		return proxyServer;
	}

	public Integer getProxyPort() {
		return proxyPort;
	}

	public boolean isProxyAuthentication() {
		return proxyAuthentication;
	}
	
	public boolean isProxyUseHttps() {
		return proxyUseHttps;
	}

	public String getProxyUsername() {
		return proxyUsername;
	}

	public String getProxyPassword() {
		return proxyPassword;
	}
	
	public void setupProxy(HttpUriRequestBase request) {
		if(isWindows && useSystemProxy) {
			HttpHost proxy = null;
			if(WindowsRegistry.isProxyEnable()) {
				String proxyAddress = WindowsRegistry.getProxyServer();
				if(proxyAddress != null) {
					String hostName;
					String hostAddress;
					if(WebUtilities.isIpAddress(request.getAuthority().toString())) {
						hostAddress = request.getAuthority().toString();
						hostName = WebUtilities.resolveHostName(hostAddress);
					} else {
						hostName = request.getAuthority().toString();
						hostAddress = WebUtilities.resolveIp(hostName);
					}
					
					boolean bypassProxy = false;
					for(final String bypassAddress : WindowsRegistry.getBypassAddresses()) {
						final int indexOfStar = bypassAddress.indexOf('*');
						final String bypassPrefix = (indexOfStar == -1) ? bypassAddress : bypassAddress.substring(0, indexOfStar);
						if(bypassPrefix.length() == 0) {
							// If bypass address starts with *, skip it
							continue;
						}
						if(((hostName != null) && hostName.startsWith(bypassPrefix)) ||
						   ((hostAddress != null) && hostAddress.startsWith(bypassPrefix))) {
							bypassProxy = true;
							break;
						}
					}
					
					if(!bypassProxy) {
						String[] array = proxyAddress.split(":");
						String proxyHost = array[0];
						String proxyPort = array[1];
						proxy = new HttpHost(proxyUseHttps ? "https" : "http", proxyHost, Integer.parseInt(proxyPort));
					}
				}
			}
			RequestConfig config = RequestConfig.custom().setProxy(proxy).build();
			request.setConfig(config);
		}
		else if(!StringUtils.isEmpty(proxyServer)) {
			HttpHost proxy = new HttpHost(proxyUseHttps ? "https" : "http", proxyServer, proxyPort);
			RequestConfig config = RequestConfig.custom().setProxy(proxy).build();
			request.setConfig(config);
		}
		else {
			RequestConfig config = RequestConfig.custom().build();
			request.setConfig(config);
		}
	}
	
	public CredentialsProvider getProxyCredentialsProvider(HttpHost proxy) {
		BasicCredentialsProvider credsProvider = new BasicCredentialsProvider();
		if(proxy != null && proxyAuthentication) {
			credsProvider.setCredentials(
					new AuthScope(proxy.getHostName(), proxy.getPort()), 
					new UsernamePasswordCredentials(proxyUsername, proxyPassword != null ? proxyPassword.toCharArray() : null));
		}
		return credsProvider;
	}
}
