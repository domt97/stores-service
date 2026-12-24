package com.dotran.oms.store.application.service.merchant;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.store.application.command.merchant.CreateMerchantCmd;
import com.dotran.oms.store.application.dto.MerchantDto;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.mapper.MerchantDataMapper;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.MerchantRegistrationCounterRepository;
import com.dotran.oms.store.application.repository.MerchantRepository;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.application.service.member.MemberUserIds;
import com.dotran.oms.store.application.usecase.merchant.CreateMerchantUseCase;
import com.dotran.oms.store.domain.exception.MerchantCodeAlreadyExistsException;
import com.dotran.oms.store.domain.exception.MerchantLimitReachedException;
import com.dotran.oms.store.domain.model.Merchant;
import com.dotran.oms.store.domain.model.MerchantMember;
import com.dotran.oms.core.domain.id.UserId;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.temporal.ChronoUnit;

/**
 * Seller self-registration (BR-MER-06): the merchant is ACTIVE immediately (BR-MER-05). The signed-in
 * registrant becomes its OWNER (BR-MER-08), with the OWNER's MerchantMemberChanged snapshot, in the same transaction.
 * One account registers at most {@link Merchant#MAX_REGISTERED_PER_USER} (BR-MER-11). The code is checked first, so a
 * repeat after a lost answer is told that the code is taken, also after the last allowed registration.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class CreateMerchantService implements CreateMerchantUseCase {

    private final MerchantRepository merchantRepository;
    private final MerchantDataMapper merchantDataMapper;
    private final MerchantMemberRepository memberRepository;
    private final MerchantRegistrationCounterRepository registrationCounter;
    private final OutboxEventRepository outboxEventRepository;
    private final OutboxEventHelper outboxEventHelper;
    private final Clock clock;

    @Override
    @Transactional(timeout = 10)
    public MerchantDto create(CreateMerchantCmd cmd) {
        // The token's sub is only checked by oms-core's UserId rule; a member id must also be one order-service accepts.
        UserId registrant = MemberUserIds.require(cmd.getRegistrant().getValue());
        Merchant merchant = Merchant.register(cmd.getCode(), cmd.getName());

        if (merchantRepository.existsByCode(merchant.getCode())) {
            throw new MerchantCodeAlreadyExistsException();
        }
        // The first write, so its row is the first lock; a registration that fails later gives the place back.
        if (!registrationCounter.countOne(registrant, Merchant.MAX_REGISTERED_PER_USER)) {
            throw new MerchantLimitReachedException();
        }

        Merchant created = merchantRepository.create(merchant);
        MerchantMember owner = MerchantMember.newOwner(created.getId(), registrant, registrant,
                clock.instant().truncatedTo(ChronoUnit.MICROS));
        memberRepository.insert(owner);
        outboxEventRepository.save(outboxEventHelper.createMerchantMemberChangedOutboxEvent(owner, 0));
        log.info("Merchant registered: id = {}, code = {}, owner memberId = {}", created.getId().getValue(),
                created.getCode(), owner.getId().getValue());
        return merchantDataMapper.toMerchantDto(created);
    }
}
