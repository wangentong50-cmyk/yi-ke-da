package com.example.ykdsummer.storefront;

import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.DefaultApplicationArguments;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StorefrontBootstrapTest {
    private static final String DEVICE_ID = "00000000-0000-0000-0000-000000000001";

    @Test
    void localModeReusesAnExistingDeviceWithoutRotatingItsActivationSecret() {
        var repository = mock(StorefrontIdentityRepository.class);
        var turns = mock(StorefrontTurnStore.class);
        var drafts = mock(StorefrontPhotoDraftService.class);
        when(repository.activeDeviceById(DEVICE_ID)).thenReturn(Optional.of(
                new StorefrontIdentityRepository.Device(DEVICE_ID, 1, "default-store", "门店",
                        "kiosk-1", "测试屏幕", Instant.now())));

        var factory = new StaticListableBeanFactory();
        factory.addBean("storefrontIdentityRepository", repository);
        var bootstrap = new StorefrontBootstrap(new StorefrontProperties(),
                factory.getBeanProvider(StorefrontIdentityRepository.class), turns, drafts, true, false);

        assertDoesNotThrow(() -> bootstrap.run(new DefaultApplicationArguments(new String[0])));
        verify(repository).activeDeviceById(DEVICE_ID);
        verify(repository, never()).provisionDevice(anyString(), anyString(), anyString(), anyString(),
                anyString(), anyString(), any(Instant.class));
    }

    @Test
    void productionModeStillRequiresAConfiguredActivationSecret() {
        var repository = mock(StorefrontIdentityRepository.class);
        var factory = new StaticListableBeanFactory();
        factory.addBean("storefrontIdentityRepository", repository);
        var bootstrap = new StorefrontBootstrap(new StorefrontProperties(),
                factory.getBeanProvider(StorefrontIdentityRepository.class), mock(StorefrontTurnStore.class),
                mock(StorefrontPhotoDraftService.class), true, true);

        assertThrows(IllegalStateException.class,
                () -> bootstrap.run(new DefaultApplicationArguments(new String[0])));
        verify(repository, never()).activeDeviceById(anyString());
    }
}
