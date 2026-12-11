/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.infrastructure.core.config.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import javax.sql.DataSource;
import org.apache.fineract.infrastructure.cache.PlatformCacheConfiguration;
import org.apache.fineract.infrastructure.cache.domain.CacheType;
import org.apache.fineract.infrastructure.cache.service.RuntimeDelegatingCacheManager;
import org.apache.fineract.infrastructure.core.config.FineractProperties;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.security.service.AuthTenantDetailsService;
import org.apache.fineract.infrastructure.security.service.AuthTenantDetailsServiceJdbc;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.cache.jcache.JCacheCacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * Switches the cache to Ehcache in an application started the way {@code java -jar fineract-provider.jar} starts it.
 * There, {@code java.class.path} names only the boot jar, whose top level holds this module's classes, and the jars of
 * the other modules are reachable only through the class loader Spring Boot's launcher creates for them.
 * {@link CacheConfig} creates one Ehcache cache for each cache name it finds on the caching annotations, so a name
 * declared only in another module (such as {@code tenantsById}, which the authentication filter uses on every request)
 * has to be found there too.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CacheConfigTest {

    private static final String TENANT = "default";

    private final DataSource tenantDataSource = mock(DataSource.class);
    private AnnotationConfigApplicationContext context;
    private URLClassLoader launcherClassLoader;
    private RuntimeDelegatingCacheManager cacheManager;
    private AuthTenantDetailsService tenantDetailsService;

    @BeforeAll
    void startAsFromBootJar() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(tenantDataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenAnswer(invocation -> tenantRow());

        String classPath = System.getProperty("java.class.path");
        ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
        launcherClassLoader = new URLClassLoader("launcher", urls(classPath), contextClassLoader);
        String bootJar = Path.of(CacheConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        try {
            System.setProperty("java.class.path", bootJar);
            Thread.currentThread().setContextClassLoader(launcherClassLoader);
            context = new AnnotationConfigApplicationContext();
            context.registerBean(FineractProperties.class, CacheConfigTest::cacheProperties);
            context.registerBean("hikariTenantDataSource", DataSource.class, () -> tenantDataSource);
            context.register(CacheConfig.class, RuntimeDelegatingCacheManager.class, PlatformCacheConfiguration.class,
                    AuthTenantDetailsServiceJdbc.class);
            context.refresh();
        } finally {
            Thread.currentThread().setContextClassLoader(contextClassLoader);
            System.setProperty("java.class.path", classPath);
        }
        cacheManager = context.getBean("runtimeDelegatingCacheManager", RuntimeDelegatingCacheManager.class);
        tenantDetailsService = context.getBean(AuthTenantDetailsService.class);
    }

    @AfterAll
    void stop() throws Exception {
        if (context != null) {
            javax.cache.CacheManager ehcache = context.getBean("ehCacheManager", JCacheCacheManager.class).getCacheManager();
            context.close();
            if (ehcache != null) {
                ehcache.close();
            }
        }
        if (launcherClassLoader != null) {
            launcherClassLoader.close();
        }
    }

    @BeforeEach
    void startWithoutCache() {
        cacheManager.switchToCache(true, CacheType.NO_CACHE);
        clearInvocations(tenantDataSource);
    }

    @Test
    void tenantLookupWorksAfterSwitchingToEhcache() throws SQLException {
        cacheManager.switchToCache(false, CacheType.SINGLE_NODE);

        FineractPlatformTenant first = tenantDetailsService.loadTenantById(TENANT, false);
        FineractPlatformTenant second = tenantDetailsService.loadTenantById(TENANT, false);

        assertThat(first.getTenantIdentifier()).isEqualTo(TENANT);
        assertThat(second).isEqualTo(first);
        // The second lookup is answered by Ehcache
        verify(tenantDataSource, times(1)).getConnection();
    }

    @Test
    void tenantLookupWorksAfterSwitchingBackToNoCache() throws SQLException {
        cacheManager.switchToCache(false, CacheType.SINGLE_NODE);
        tenantDetailsService.loadTenantById(TENANT, false);

        cacheManager.switchToCache(true, CacheType.NO_CACHE);
        FineractPlatformTenant tenant = tenantDetailsService.loadTenantById(TENANT, false);
        tenantDetailsService.loadTenantById(TENANT, false);

        assertThat(tenant.getTenantIdentifier()).isEqualTo(TENANT);
        verify(tenantDataSource, times(3)).getConnection();
    }

    @Test
    void ehcacheHasTheCachesDeclaredInTheOtherModules() {
        JCacheCacheManager ehcache = context.getBean("ehCacheManager", JCacheCacheManager.class);

        // Declared in fineract-security (the first two), fineract-core (the next four), fineract-investor, and this
        // module
        assertThat(ehcache.getCacheNames()).contains("tenantsById", "usersByUsername", "configByName", "currencies", "payment_types",
                "paymentTypesWithCode", "externalAssetOwnerLoanProductAttributes", "users", "offices", "calendarInstances");
    }

    private static FineractProperties cacheProperties() {
        FineractProperties.FineractCacheDetails defaultTemplate = new FineractProperties.FineractCacheDetails();
        defaultTemplate.setTtl(Duration.ofMinutes(1));
        defaultTemplate.setMaximumEntries(1000);
        FineractProperties.FineractCache cache = new FineractProperties.FineractCache();
        cache.setDefaultTemplate(defaultTemplate);
        FineractProperties properties = new FineractProperties();
        properties.setCache(cache);
        return properties;
    }

    private static ResultSet tenantRow() throws SQLException {
        ResultSet row = mock(ResultSet.class);
        when(row.next()).thenReturn(true, false);
        when(row.getLong("id")).thenReturn(1L);
        when(row.getString("identifier")).thenReturn(TENANT);
        when(row.getString("name")).thenReturn("Default Tenant");
        when(row.getString("timezoneId")).thenReturn("UTC");
        return row;
    }

    private static URL[] urls(String classPath) {
        return Arrays.stream(classPath.split(File.pathSeparator)).map(entry -> {
            try {
                return new File(entry).toURI().toURL();
            } catch (MalformedURLException e) {
                throw new IllegalArgumentException(entry, e);
            }
        }).toArray(URL[]::new);
    }
}
