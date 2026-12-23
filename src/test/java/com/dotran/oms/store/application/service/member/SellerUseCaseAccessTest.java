package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.store.application.command.collection.AddProductCollectionCmd;
import com.dotran.oms.store.application.command.collection.CreateStoreCollectionCmd;
import com.dotran.oms.store.application.command.collection.GetCollectionDetailCmd;
import com.dotran.oms.store.application.command.collection.GetCollectionProductsCmd;
import com.dotran.oms.store.application.command.collection.GetListCollectionCmd;
import com.dotran.oms.store.application.command.collection.RemoveProductCollectionCmd;
import com.dotran.oms.store.application.command.store.AddStoreAvailabilityCmd;
import com.dotran.oms.store.application.command.store.CancelStoreAvailabilityCmd;
import com.dotran.oms.store.application.command.store.CloseStoreCmd;
import com.dotran.oms.store.application.command.store.CreateStoreCmd;
import com.dotran.oms.store.application.command.store.ReopenStoreCmd;
import com.dotran.oms.store.application.command.storeconfig.UpdateStoreConfigCmd;
import com.dotran.oms.store.application.command.storeproduct.CreateStoreProductCmd;
import com.dotran.oms.store.application.command.storeproduct.UpdateStoreProductCmd;
import com.dotran.oms.store.application.service.collection.AddProductCollectionService;
import com.dotran.oms.store.application.service.collection.CreateStoreCollectionService;
import com.dotran.oms.store.application.service.collection.GetCollectionProductsService;
import com.dotran.oms.store.application.service.collection.GetListStoreCollectionService;
import com.dotran.oms.store.application.service.collection.GetStoreCollectionService;
import com.dotran.oms.store.application.service.collection.RemoveProductFromCollectionService;
import com.dotran.oms.store.application.service.merchant.GetMerchantService;
import com.dotran.oms.store.application.service.store.AddStoreAvailabilityService;
import com.dotran.oms.store.application.service.store.CancelStoreAvailabilityService;
import com.dotran.oms.store.application.service.store.CloseStoreService;
import com.dotran.oms.store.application.service.store.CreateStoreService;
import com.dotran.oms.store.application.service.store.ReopenStoreService;
import com.dotran.oms.store.application.service.storeconfig.SettingBusinessHourService;
import com.dotran.oms.store.application.service.storeconfig.SettingStoreConfigService;
import com.dotran.oms.store.application.service.storeproduct.CreateStoreProductUseCaseService;
import com.dotran.oms.store.application.service.storeproduct.UpdateStoreProductService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * Every seller use case asks {@link SellerAccessGuard} <b>first</b>, with the right check and its own merchant, store and
 * actor: when it refuses, no other collaborator was touched, so nothing was read, written or published. The two import use
 * cases check after the shape of their input ({@code ImportProductServiceTest}, {@code CreateImportUploadServiceTest}).
 */
@DisplayName("Seller use cases: the access check comes first")
class SellerUseCaseAccessTest {

    private static final MerchantId M = MerchantId.newMerchantId();
    private static final StoreId S = StoreId.newStoreId();
    private static final UserId A = UserId.of("kc-lan");

    private static final Consumer<SellerAccessGuard> LOCK_EDITOR = g -> g.lockStoreEditor(M, S, A);
    private static final Consumer<SellerAccessGuard> READ = g -> g.requireStoreRead(M, S, A);

    private static <T> Arguments useCase(Class<T> service, Consumer<SellerAccessGuard> check, Consumer<T> call) {
        return arguments(service.getSimpleName(), service, check, call);
    }

    static Stream<Arguments> useCases() {
        return Stream.of(
                useCase(GetMerchantService.class, g -> g.requireMember(M, A), s -> s.getById(M, A)),
                useCase(CreateStoreService.class, g -> g.lockOwner(M, A),
                        s -> s.create(CreateStoreCmd.builder().merchantId(M).actor(A).build())),
                useCase(CloseStoreService.class, LOCK_EDITOR,
                        s -> s.close(CloseStoreCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(ReopenStoreService.class, LOCK_EDITOR,
                        s -> s.reopen(ReopenStoreCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(AddStoreAvailabilityService.class, LOCK_EDITOR,
                        s -> s.add(AddStoreAvailabilityCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(CancelStoreAvailabilityService.class, LOCK_EDITOR,
                        s -> s.cancel(new CancelStoreAvailabilityCmd(M, S, null, A))),
                useCase(SettingBusinessHourService.class, LOCK_EDITOR,
                        s -> s.setupBusinessHour(M.getValue(), S.getValue(), List.of(), A)),
                useCase(SettingStoreConfigService.class, LOCK_EDITOR,
                        s -> s.setupStoreConfig(M.getValue(), S.getValue(), UpdateStoreConfigCmd.builder().build(), A)),
                useCase(CreateStoreProductUseCaseService.class, LOCK_EDITOR,
                        s -> s.createProduct(CreateStoreProductCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(UpdateStoreProductService.class, LOCK_EDITOR,
                        s -> s.updateProduct(UpdateStoreProductCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(CreateStoreCollectionService.class, LOCK_EDITOR,
                        s -> s.create(CreateStoreCollectionCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(AddProductCollectionService.class, LOCK_EDITOR, s -> s.addProductsToCollection(
                        AddProductCollectionCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(RemoveProductFromCollectionService.class, LOCK_EDITOR, s -> s.removeProducts(
                        RemoveProductCollectionCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(GetListStoreCollectionService.class, READ, s -> s.getListCollectionByStoreId(
                        GetListCollectionCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(GetStoreCollectionService.class, READ, s -> s.getCollectionById(
                        GetCollectionDetailCmd.builder().merchantId(M).storeId(S).actor(A).build())),
                useCase(GetCollectionProductsService.class, READ, s -> s.getProducts(
                        GetCollectionProductsCmd.builder().merchantId(M).storeId(S).actor(A).build(), null)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("useCases")
    @DisplayName("refused → the guard's error, nothing else touched")
    void guardFirst(String name, Class<?> service, Consumer<SellerAccessGuard> check, Consumer<Object> call)
            throws Exception {
        SellerAccessGuard guard = mock(SellerAccessGuard.class);
        // Only this check, with these ids, refuses: a use case that calls another one runs on and fails below.
        check.accept(doThrow(new ForbiddenException()).when(guard));
        Constructor<?> constructor = service.getConstructors()[0];
        List<Object> others = new ArrayList<>();
        Object[] args = Stream.of(constructor.getParameterTypes()).map(type -> {
            if (type == SellerAccessGuard.class) {
                return guard;
            }
            Object other = mock(type);
            others.add(other);
            return other;
        }).toArray();
        Object useCase = constructor.newInstance(args);

        assertThatThrownBy(() -> call.accept(useCase)).isInstanceOf(ForbiddenException.class);

        verifyNoInteractions(others.toArray());
        check.accept(org.mockito.Mockito.verify(guard));
        verifyNoMoreInteractions(guard);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("useCases")
    @DisplayName("a write that locks the member's row has a 10 s deadline, so an OWNER can still remove the member")
    void lockingWritesHaveADeadline(String name, Class<?> service, Consumer<SellerAccessGuard> check,
                                    Consumer<Object> call) {
        SellerAccessGuard guard = mock(SellerAccessGuard.class);
        check.accept(guard);
        assumeTrue(mockingDetails(guard).getInvocations().iterator().next().getMethod().getName().startsWith("lock"),
                "a read: it locks no member row");
        List<Integer> timeouts = Stream.of(service.getDeclaredMethods())
                .map(method -> method.getAnnotation(Transactional.class))
                .filter(Objects::nonNull).map(Transactional::timeout).toList();

        assertThat(timeouts).containsExactly(10);
    }
}
