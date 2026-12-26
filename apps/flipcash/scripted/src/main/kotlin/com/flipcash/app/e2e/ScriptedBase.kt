package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.account.v1.FlipcashAccountService
import com.codeinc.flipcash.gen.chat.v1.ChatService
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.profile.v1.ProfileService
import com.codeinc.opencode.gen.account.v1.OcpAccountService
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.google.protobuf.ByteString
import com.codeinc.flipcash.gen.profile.v1.Model as ProfileModel
import com.codeinc.opencode.gen.common.v1.Model as OcpCommonModel

internal const val SUBMIT_INTENT = "ocp.transaction.v1.Transaction/SubmitIntent"

internal fun ScriptedCalls.registerBase() {
    hold("flipcash.event.v1.EventStreaming/StreamEvents")
    hold("ocp.currency.v1.Currency/StreamLiveMintData")

    reply("flipcash.account.v1.Account/GetUnauthenticatedUserFlags") {
        FlipcashAccountService.GetUnauthenticatedUserFlagsRequest.parseFrom(request)
        FlipcashAccountService.GetUnauthenticatedUserFlagsResponse.newBuilder()
            .setResult(FlipcashAccountService.GetUnauthenticatedUserFlagsResponse.Result.OK)
            .setUserFlags(FlipcashAccountService.UserFlags.getDefaultInstance())
            .build().toByteArray()
    }

    // Android's login stays on the landing screen until the account reads as registered.
    reply("flipcash.account.v1.Account/GetUserFlags") {
        FlipcashAccountService.GetUserFlagsRequest.parseFrom(request)
        // A feature cannot replace this method, so a withdrawal's flat fee is read from its state.
        val withdrawal = state.withdrawal
        val response = FlipcashAccountService.GetUserFlagsResponse.newBuilder()
        if (withdrawal?.flagsDenied == true) {
            response.setResult(FlipcashAccountService.GetUserFlagsResponse.Result.DENIED)
        } else {
            val flags = FlipcashAccountService.UserFlags.newBuilder().setIsRegisteredAccount(true)
            withdrawal?.let { flags.setWithdrawalFeeAmount(it.flatFeeQuarks) }
            response.setResult(FlipcashAccountService.GetUserFlagsResponse.Result.OK).setUserFlags(flags)
        }
        response.build().toByteArray()
    }

    reply("flipcash.account.v1.Account/Login") {
        state.withdrawal?.refuseIfReadOnly()
        val auth = FlipcashAccountService.LoginRequest.parseFrom(request).auth
        // The first login's owner key is the payer; a later login with another key cannot pay.
        if (state.owner == null && auth.hasKeyPair()) state.owner = auth.keyPair.pubKey.value.takeIf { it.size() == 32 }
        FlipcashAccountService.LoginResponse.newBuilder()
            .setResult(FlipcashAccountService.LoginResponse.Result.OK)
            .setUserId(state.user)
            .build().toByteArray()
    }

    reply("flipcash.profile.v1.Profile/GetProfile") {
        val parsed = ProfileService.GetProfileRequest.parseFrom(request)
        ProfileService.GetProfileResponse.newBuilder()
            .setResult(ProfileService.GetProfileResponse.Result.OK)
            .setUserProfile(
                ProfileModel.UserProfile.newBuilder()
                    .setUserId(parsed.userId)
                    .setDisplayName(state.profiles[parsed.userId] ?: state.profiles.getValue(state.user)),
            )
            .build().toByteArray()
    }

    reply(SUBMIT_INTENT, admit = {
        // Accepts only the open-accounts intent a login submits, without verifying it, so no
        // payment can look like it went through.
        state.withdrawal?.refuseIfReadOnly()
        val parsed = OcpTransactionService.SubmitIntentRequest.parseFrom(request)
        val isOpenAccounts = parsed.requestCase == OcpTransactionService.SubmitIntentRequest.RequestCase.SUBMIT_ACTIONS &&
            parsed.submitActions.metadata.typeCase == OcpTransactionService.Metadata.TypeCase.OPEN_ACCOUNTS
        if (!isOpenAccounts) throw ScriptedRefusal("SubmitIntent accepts only open-accounts intents")
    }) {
        OcpTransactionService.SubmitIntentResponse.newBuilder()
            .setSuccess(
                OcpTransactionService.SubmitIntentResponse.Success.newBuilder()
                    .setCode(OcpTransactionService.SubmitIntentResponse.Success.Code.OK),
            )
            .build().toByteArray()
    }

    reply("ocp.account.v1.Account/GetTokenAccountInfos") {
        // The account address is the owner's key.
        val parsed = OcpAccountService.GetTokenAccountInfosRequest.parseFrom(request)
        val owner = parsed.owner
        OcpAccountService.GetTokenAccountInfosResponse.newBuilder()
            .setResult(OcpAccountService.GetTokenAccountInfosResponse.Result.OK)
            .putTokenAccountInfos(
                USDF_BASE58,
                OcpAccountService.TokenAccountInfo.newBuilder()
                    .setAddress(owner)
                    .setOwner(owner)
                    .setAuthority(owner)
                    .setMint(usdfMint())
                    .setAccountType(OcpCommonModel.AccountType.PRIMARY)
                    .setBalanceSource(OcpAccountService.TokenAccountInfo.BalanceSource.BALANCE_SOURCE_BLOCKCHAIN)
                    // Unset reads as an unlocked timelock, and the app swaps its stack for AppRestricted.
                    .setManagementState(OcpAccountService.TokenAccountInfo.ManagementState.MANAGEMENT_STATE_LOCKED)
                    .setBlockchainState(OcpAccountService.TokenAccountInfo.BlockchainState.BLOCKCHAIN_STATE_EXISTS)
                    .setBalance(state.balance)
                    .build(),
            )
            .build().toByteArray()
    }

    reply("ocp.currency.v1.Currency/GetMints") {
        OcpCurrencyService.GetMintsRequest.parseFrom(request)
        OcpCurrencyService.GetMintsResponse.newBuilder()
            .setResult(OcpCurrencyService.GetMintsResponse.Result.OK)
            .putMetadataByAddress(
                USDF_BASE58,
                OcpCurrencyService.Mint.newBuilder()
                    .setAddress(usdfMint())
                    .setDecimals(6)
                    .setName("USDF")
                    .setSymbol("USDF")
                    .build(),
            )
            .build().toByteArray()
    }

    reply("flipcash.chat.v1.Chat/GetGroupChatFeed") {
        ChatService.GetGroupChatFeedRequest.parseFrom(request)
        ChatService.GetGroupChatFeedResponse.newBuilder()
            .setResult(ChatService.GetGroupChatFeedResponse.Result.OK)
            .build().toByteArray()
    }

    reply("flipcash.chat.v1.Chat/GetDmChatFeed") {
        ChatService.GetDmChatFeedRequest.parseFrom(request)
        ChatService.GetDmChatFeedResponse.newBuilder()
            .setResult(ChatService.GetDmChatFeedResponse.Result.OK)
            .build().toByteArray()
    }
}

/** The USDF mint, base58 (the map key the balance and mint replies use). */
private const val USDF_BASE58 = "5AMAA9JV9H97YYVxx8F6FsCMmTwXSuTTQneiup4RYAUQ"

private fun usdfMint(): OcpCommonModel.SolanaAccountId =
    OcpCommonModel.SolanaAccountId.newBuilder()
        .setValue(ByteString.copyFrom(com.getcode.vendor.Base58.decode(USDF_BASE58)))
        .build()

internal fun userId(bytes: ByteArray): Common.UserId =
    Common.UserId.newBuilder().setValue(ByteString.copyFrom(bytes)).build()
