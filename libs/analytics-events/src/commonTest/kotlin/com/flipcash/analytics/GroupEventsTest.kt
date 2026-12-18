package com.flipcash.analytics

import com.flipcash.analytics.events.GroupEvents
import kotlin.test.Test
import kotlin.test.assertEquals

class GroupEventsTest {

    @Test
    fun newOpenedLeavesOutAnAbsentType() {
        assertEquals(AnalyticsEvent("Group: New Opened", emptyMap()), GroupEvents.newOpened())
    }

    @Test
    fun newOpenedCarriesEveryTypeByItsWireString() {
        assertEquals(
            listOf("Private", "Community"),
            GroupType.entries.map {
                val event = GroupEvents.newOpened(it)
                assertEquals(AnalyticsEvent("Group: New Opened", mapOf("Type" to event.properties.getValue("Type"))), event)
                (event.properties.getValue("Type") as PropertyValue.Text).value
            },
        )
    }

    @Test
    fun inviteLinkCreatedAndRevokedCarryTheOutcome() {
        assertEquals(
            AnalyticsEvent("Group: Invite Link Created", mapOf("State" to PropertyValue.Text("Success"))),
            GroupEvents.inviteLinkCreated(State.SUCCESS, null),
        )
        assertEquals(
            AnalyticsEvent(
                "Group: Invite Link Revoked",
                mapOf("State" to PropertyValue.Text("Failure"), "Error" to PropertyValue.Text("Denied")),
            ),
            GroupEvents.inviteLinkRevoked(State.FAILURE, "Denied"),
        )
    }

    @Test
    fun joinRequestApprovedAndDeniedCarryTheOutcome() {
        assertEquals(
            AnalyticsEvent("Group: Join Request Approved", mapOf("State" to PropertyValue.Text("Success"))),
            GroupEvents.joinRequestApproved(State.SUCCESS, null),
        )
        assertEquals(
            AnalyticsEvent(
                "Group: Join Request Denied",
                mapOf("State" to PropertyValue.Text("Failure"), "Error" to PropertyValue.Text("Network")),
            ),
            GroupEvents.joinRequestDenied(State.FAILURE, "Network"),
        )
    }

    @Test
    fun memberSilencedCarriesEveryDurationByItsWireString() {
        assertEquals(
            listOf("1 Hour", "8 Hours", "1 Week", "Forever"),
            SilenceDuration.entries.map {
                val event = GroupEvents.memberSilenced(it, State.SUCCESS, null)
                assertEquals(
                    AnalyticsEvent(
                        "Group: Member Silenced",
                        mapOf("Duration" to event.properties.getValue("Duration"), "State" to PropertyValue.Text("Success")),
                    ),
                    event,
                )
                (event.properties.getValue("Duration") as PropertyValue.Text).value
            },
        )
    }

    @Test
    fun memberRemovedCarriesTheOutcome() {
        assertEquals(
            AnalyticsEvent(
                "Group: Member Removed",
                mapOf("State" to PropertyValue.Text("Failure"), "Error" to PropertyValue.Text("Denied")),
            ),
            GroupEvents.memberRemoved(State.FAILURE, "Denied"),
        )
    }

    @Test
    fun createdCarriesStateGateMintAndPicture() {
        assertEquals(
            AnalyticsEvent(
                "Group: Created",
                mapOf(
                    "State" to PropertyValue.Text("Success"),
                    "Gate Mint" to PropertyValue.Text("mint"),
                    "Has Picture" to PropertyValue.Flag(true),
                ),
            ),
            GroupEvents.created(State.SUCCESS, null, "mint", true),
        )
    }

    @Test
    fun createdLeavesOutAnAbsentGateMint() {
        assertEquals(
            AnalyticsEvent(
                "Group: Created",
                mapOf(
                    "State" to PropertyValue.Text("Failure"),
                    "Error" to PropertyValue.Text("RulesNotSatisfied"),
                    "Has Picture" to PropertyValue.Flag(false),
                ),
            ),
            GroupEvents.created(State.FAILURE, "RulesNotSatisfied", null, false),
        )
    }

    @Test
    fun editedCarriesEveryFieldByItsWireString() {
        assertEquals(
            listOf("Name", "Picture"),
            GroupField.entries.map {
                val event = GroupEvents.edited(it, State.SUCCESS, null)
                assertEquals("Group: Edited", event.name)
                (event.properties.getValue("Field") as PropertyValue.Text).value
            },
        )
        assertEquals(
            AnalyticsEvent(
                "Group: Edited",
                mapOf(
                    "Field" to PropertyValue.Text("Name"),
                    "State" to PropertyValue.Text("Failure"),
                    "Error" to PropertyValue.Text("Denied"),
                ),
            ),
            GroupEvents.edited(GroupField.NAME, State.FAILURE, "Denied"),
        )
    }

    @Test
    fun inviteSheetOpenedCarriesSourceAndMemberCount() {
        assertEquals(
            listOf("Chat", "Profile"),
            GroupInviteSheetSource.entries.map {
                (GroupEvents.inviteSheetOpened(it, 0).properties.getValue("Source") as PropertyValue.Text).value
            },
        )
        assertEquals(
            AnalyticsEvent(
                "Group: Invite Sheet Opened",
                mapOf("Source" to PropertyValue.Text("Profile"), "Member Count" to PropertyValue.Number(12.0)),
            ),
            GroupEvents.inviteSheetOpened(GroupInviteSheetSource.PROFILE, 12),
        )
    }

    @Test
    fun inviteSharedCarriesEveryMethodByItsWireString() {
        assertEquals(
            listOf("Share", "Copy", "Download"),
            GroupInviteMethod.entries.map {
                val event = GroupEvents.inviteShared(it)
                assertEquals(AnalyticsEvent("Group: Invite Shared", mapOf("Method" to event.properties.getValue("Method"))), event)
                (event.properties.getValue("Method") as PropertyValue.Text).value
            },
        )
    }

    @Test
    fun cardShownCarriesMemberCount() {
        assertEquals(
            AnalyticsEvent("Group: Card Shown", mapOf("Member Count" to PropertyValue.Number(7.0))),
            GroupEvents.cardShown(7),
        )
    }

    @Test
    fun inviteFollowedCarriesEverySourceByItsWireString() {
        assertEquals(
            listOf("Link", "QR", "Chat Card"),
            GroupInviteSource.entries.map {
                val event = GroupEvents.inviteFollowed(it)
                assertEquals(AnalyticsEvent("Group: Invite Followed", mapOf("Source" to event.properties.getValue("Source"))), event)
                (event.properties.getValue("Source") as PropertyValue.Text).value
            },
        )
    }

    @Test
    fun gateShownCarriesAccessGateMintAndMemberCount() {
        assertEquals(
            listOf("Eligible", "Blocked"),
            GroupAccess.entries.map {
                (GroupEvents.gateShown(it, null, 0).properties.getValue("Access") as PropertyValue.Text).value
            },
        )
        assertEquals(
            AnalyticsEvent(
                "Group: Gate Shown",
                mapOf(
                    "Access" to PropertyValue.Text("Blocked"),
                    "Gate Mint" to PropertyValue.Text("mint"),
                    "Member Count" to PropertyValue.Number(3.0),
                ),
            ),
            GroupEvents.gateShown(GroupAccess.BLOCKED, "mint", 3),
        )
    }

    @Test
    fun gateFundingTappedCarriesMethodAndGateMint() {
        assertEquals(
            listOf("Buy Token", "Add Cash"),
            GroupGateFunding.entries.map {
                (GroupEvents.gateFundingTapped(it, null).properties.getValue("Method") as PropertyValue.Text).value
            },
        )
        assertEquals(
            AnalyticsEvent(
                "Group: Gate Funding Tapped",
                mapOf("Method" to PropertyValue.Text("Buy Token"), "Gate Mint" to PropertyValue.Text("mint")),
            ),
            GroupEvents.gateFundingTapped(GroupGateFunding.BUY_TOKEN, "mint"),
        )
        assertEquals(
            AnalyticsEvent("Group: Gate Funding Tapped", mapOf("Method" to PropertyValue.Text("Add Cash"))),
            GroupEvents.gateFundingTapped(GroupGateFunding.ADD_CASH, null),
        )
    }

    @Test
    fun joinedCarriesStateMemberCountAndGated() {
        assertEquals(
            AnalyticsEvent(
                "Group: Joined",
                mapOf(
                    "State" to PropertyValue.Text("Failure"),
                    "Error" to PropertyValue.Text("Network"),
                    "Member Count" to PropertyValue.Number(7.0),
                    "Gated" to PropertyValue.Flag(true),
                ),
            ),
            GroupEvents.joined(State.FAILURE, "Network", 7, true),
        )
    }

    @Test
    fun joinedForAPrivateGroupSendsGatedFalse() {
        assertEquals(
            AnalyticsEvent(
                "Group: Joined",
                mapOf(
                    "State" to PropertyValue.Text("Success"),
                    "Member Count" to PropertyValue.Number(5.0),
                    "Gated" to PropertyValue.Flag(false),
                ),
            ),
            GroupEvents.joined(State.SUCCESS, null, 5, false),
        )
    }

    @Test
    fun leftCarriesStateAndMemberCount() {
        assertEquals(
            AnalyticsEvent(
                "Group: Left",
                mapOf("State" to PropertyValue.Text("Success"), "Member Count" to PropertyValue.Number(4.0)),
            ),
            GroupEvents.left(State.SUCCESS, null, 4),
        )
    }

    @Test
    fun infoOpenedCarriesMemberCountAndMembership() {
        assertEquals(
            AnalyticsEvent(
                "Group: Info Opened",
                mapOf("Member Count" to PropertyValue.Number(9.0), "Is Member" to PropertyValue.Flag(false)),
            ),
            GroupEvents.infoOpened(9, false),
        )
    }

    @Test
    fun joinedByInviteCarriesChatSourceAndInviter() {
        assertEquals(
            AnalyticsEvent(
                "Group: Joined",
                mapOf(
                    "State" to PropertyValue.Text("Success"),
                    "Member Count" to PropertyValue.Number(3.0),
                    "Gated" to PropertyValue.Flag(false),
                    "Chat ID" to PropertyValue.Text("0a0b"),
                    "Join Method" to PropertyValue.Text("Invite"),
                    "Source" to PropertyValue.Text("Link"),
                    "Inviter ID" to PropertyValue.Text("01ff"),
                ),
            ),
            GroupEvents.joined(
                State.SUCCESS, null, 3, false,
                chatId = "0a0b", joinMethod = JoinMethod.INVITE, source = GroupInviteSource.LINK, inviterId = "01ff",
            ),
        )
    }

    @Test
    fun joinedByApprovalCarriesTheApprover() {
        assertEquals(
            AnalyticsEvent(
                "Group: Joined",
                mapOf(
                    "State" to PropertyValue.Text("Success"),
                    "Member Count" to PropertyValue.Number(5.0),
                    "Gated" to PropertyValue.Flag(false),
                    "Chat ID" to PropertyValue.Text("0a0b"),
                    "Join Method" to PropertyValue.Text("Approved"),
                    "Approved By" to PropertyValue.Text("02ee"),
                ),
            ),
            GroupEvents.joined(
                State.SUCCESS, null, 5, false,
                chatId = "0a0b", joinMethod = JoinMethod.APPROVED, approvedBy = "02ee",
            ),
        )
    }

    @Test
    fun joinRequestedCarriesTheOutcomeAndChat() {
        assertEquals(
            AnalyticsEvent(
                "Group: Join Requested",
                mapOf("State" to PropertyValue.Text("Success"), "Chat ID" to PropertyValue.Text("0a0b")),
            ),
            GroupEvents.joinRequested(State.SUCCESS, null, "0a0b"),
        )
        assertEquals(
            AnalyticsEvent(
                "Group: Join Requested",
                mapOf(
                    "State" to PropertyValue.Text("Failure"),
                    "Error" to PropertyValue.Text("LobbyFull"),
                    "Chat ID" to PropertyValue.Text("0a0b"),
                ),
            ),
            GroupEvents.joinRequested(State.FAILURE, "LobbyFull", "0a0b"),
        )
    }

    @Test
    fun createdCarriesTheNewChatAndItsKind() {
        assertEquals(
            AnalyticsEvent(
                "Group: Created",
                mapOf(
                    "State" to PropertyValue.Text("Success"),
                    "Has Picture" to PropertyValue.Flag(false),
                    "Chat ID" to PropertyValue.Text("0a0b"),
                    "Chat" to PropertyValue.Text("Private Group"),
                ),
            ),
            GroupEvents.created(State.SUCCESS, null, null, false, chatId = "0a0b", chat = ChatKind.PRIVATE_GROUP),
        )
    }

    @Test
    fun inviteSharedAndLinkCreatedCarryTheChat() {
        assertEquals(
            AnalyticsEvent(
                "Group: Invite Shared",
                mapOf("Method" to PropertyValue.Text(GroupInviteMethod.entries.first().value), "Chat ID" to PropertyValue.Text("0a0b")),
            ),
            GroupEvents.inviteShared(GroupInviteMethod.entries.first(), chatId = "0a0b"),
        )
        assertEquals(
            AnalyticsEvent(
                "Group: Invite Link Created",
                mapOf("State" to PropertyValue.Text("Success"), "Chat ID" to PropertyValue.Text("0a0b")),
            ),
            GroupEvents.inviteLinkCreated(State.SUCCESS, null, chatId = "0a0b"),
        )
    }

    @Test
    fun chatKindAndJoinMethodSendTheirWireStrings() {
        assertEquals(listOf("DM", "Private Group", "Community"), ChatKind.entries.map { it.value })
        assertEquals(listOf("Invite", "Approved"), JoinMethod.entries.map { it.value })
    }
}
