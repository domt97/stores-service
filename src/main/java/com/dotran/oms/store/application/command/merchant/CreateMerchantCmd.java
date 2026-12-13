package com.dotran.oms.store.application.command.merchant;

import com.dotran.oms.core.domain.id.UserId;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateMerchantCmd {

    private String code;

    private String name;

    /** The signed-in user who registers (becomes the OWNER, BR-MER-06/08); null without a token (optional mode). */
    private UserId registrant;
}
