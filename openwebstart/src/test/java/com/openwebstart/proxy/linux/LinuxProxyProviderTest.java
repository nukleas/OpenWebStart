package com.openwebstart.proxy.linux;

import net.sourceforge.jnlp.config.DeploymentConfiguration;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.Collections;
import java.util.List;

import static com.openwebstart.proxy.linux.LinuxProxyProvider.LinuxProxyMode.MANUAL;
import static com.openwebstart.proxy.linux.LinuxProxyProvider.LinuxProxyMode.NO_PROXY;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LinuxProxyProviderTest {

    private static final URI HTTP_URI = URI.create("http://192.0.2.10/app.jnlp");
    private static final URI HTTPS_URI = URI.create("https://192.0.2.10/app.jnlp");
    private static final URI LOOPBACK_URI = URI.create("http://127.0.0.1/app.jnlp");

    private static final Proxy HTTP_PROXY = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.2", 8080));
    private static final Proxy HTTPS_PROXY = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.3", 8443));

    private static final List<Proxy> DIRECT = Collections.singletonList(Proxy.NO_PROXY);

    @Test
    void selectForNoProxy() throws Exception {
        // given
        final LinuxProxySettings settings = new LinuxProxySettings();
        settings.setMode(NO_PROXY);
        final LinuxProxyProvider provider = new LinuxProxyProvider(new DeploymentConfiguration(), settings);

        // when
        final List<Proxy> result = provider.select(HTTP_URI);

        // then
        assertEquals(DIRECT, result);
    }

    @Test
    void selectForManualProxy() throws Exception {
        // given
        final LinuxProxySettings settings = manualProxySettings();
        final LinuxProxyProvider provider = new LinuxProxyProvider(new DeploymentConfiguration(), settings);

        // when
        final List<Proxy> httpResult = provider.select(HTTP_URI);
        final List<Proxy> httpsResult = provider.select(HTTPS_URI);

        // then
        assertEquals(Collections.singletonList(HTTP_PROXY), httpResult);
        assertEquals(Collections.singletonList(HTTPS_PROXY), httpsResult);
    }

    @Test
    void selectForManualProxyOnlyHttpEnabled() throws Exception {
        // given
        final LinuxProxySettings settings = manualProxySettings();
        settings.setHttpsEnabled(false);
        final LinuxProxyProvider provider = new LinuxProxyProvider(new DeploymentConfiguration(), settings);

        // when
        final List<Proxy> httpResult = provider.select(HTTP_URI);
        final List<Proxy> httpsResult = provider.select(HTTPS_URI);

        // then
        assertEquals(Collections.singletonList(HTTP_PROXY), httpResult);
        assertEquals(DIRECT, httpsResult);
    }

    @Test
    void selectForManualProxyWithExclusionList() throws Exception {
        // given
        final LinuxProxySettings settings = manualProxySettings();
        settings.setExceptionsList(Collections.singletonList("192.0.2.10"));
        final LinuxProxyProvider provider = new LinuxProxyProvider(new DeploymentConfiguration(), settings);

        // when
        final List<Proxy> excludedResult = provider.select(HTTP_URI);
        final List<Proxy> otherResult = provider.select(URI.create("http://192.0.2.20/app.jnlp"));

        // then
        assertEquals(DIRECT, excludedResult);
        assertEquals(Collections.singletonList(HTTP_PROXY), otherResult);
    }

    @Test
    void selectForManualProxyWithLocalhostExcluded() throws Exception {
        // given
        final LinuxProxySettings settings = manualProxySettings();
        settings.setLocalhostExcluded(true);
        final LinuxProxyProvider provider = new LinuxProxyProvider(new DeploymentConfiguration(), settings);

        // when
        final List<Proxy> loopbackResult = provider.select(LOOPBACK_URI);
        final List<Proxy> otherResult = provider.select(HTTP_URI);

        // then
        assertEquals(DIRECT, loopbackResult);
        assertEquals(Collections.singletonList(HTTP_PROXY), otherResult);
    }

    @Test
    void selectForManualProxyWithLocalhostNotExcluded() throws Exception {
        // given
        final LinuxProxySettings settings = manualProxySettings();
        final LinuxProxyProvider provider = new LinuxProxyProvider(new DeploymentConfiguration(), settings);

        // when
        final List<Proxy> result = provider.select(LOOPBACK_URI);

        // then
        assertEquals(Collections.singletonList(HTTP_PROXY), result);
    }

    private static LinuxProxySettings manualProxySettings() {
        final LinuxProxySettings settings = new LinuxProxySettings();
        settings.setMode(MANUAL);
        settings.setHttpEnabled(true);
        settings.setHttpHost("127.0.0.2");
        settings.setHttpPort(8080);
        settings.setHttpsEnabled(true);
        settings.setHttpsHost("127.0.0.3");
        settings.setHttpsPort(8443);
        return settings;
    }
}
