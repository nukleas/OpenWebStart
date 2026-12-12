package com.openwebstart.proxy.linux;

import net.sourceforge.jnlp.config.DeploymentConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.Collections;
import java.util.List;

import static com.openwebstart.proxy.linux.LinuxProxyProvider.LinuxProxyMode.MANUAL;
import static com.openwebstart.proxy.linux.LinuxProxyProvider.LinuxProxyMode.NO_PROXY;

class LinuxProxyProviderTest {

    @Test
    void selectWithNoProxy() throws Exception {
        //given
        final LinuxProxySettings proxySettings = new LinuxProxySettings();
        proxySettings.setMode(NO_PROXY);
        final LinuxProxyProvider proxyProvider = new LinuxProxyProvider(new DeploymentConfiguration(), proxySettings);

        //when
        final List<Proxy> proxies = proxyProvider.select(new URI("http://example.com"));

        //than
        Assertions.assertEquals(Collections.singletonList(Proxy.NO_PROXY), proxies);
    }

    @Test
    void selectWithManualProxy() throws Exception {
        //given
        final LinuxProxySettings proxySettings = new LinuxProxySettings();
        proxySettings.setMode(MANUAL);
        proxySettings.setHttpEnabled(true);
        proxySettings.setHttpHost("proxy.example.com");
        proxySettings.setHttpPort(8080);
        final LinuxProxyProvider proxyProvider = new LinuxProxyProvider(new DeploymentConfiguration(), proxySettings);

        //when
        final List<Proxy> proxies = proxyProvider.select(new URI("http://example.com"));

        //than
        Assertions.assertEquals(Collections.singletonList(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("proxy.example.com", 8080))), proxies);
    }
}
