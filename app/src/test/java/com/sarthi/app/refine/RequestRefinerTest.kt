package com.sarthi.app.refine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestRefinerTest {

    @Test
    fun clearCommandsBypassModelAndRunImmediately() {
        val wa = RequestRefiner.refine("whatsapp Rahul saying I am here")
        assertTrue(wa is RefinedRequest.ClearFastAction)

        val alarm = RequestRefiner.refine("set alarm for 7 am")
        assertTrue(alarm is RefinedRequest.ClearFastAction)

        val open = RequestRefiner.refine("open YouTube")
        assertTrue(open is RefinedRequest.ClearLocalCommand)
    }

    @Test
    fun vagueOrIncompleteCommandsAskOneShortQuestionAndNeverGuess() {
        val noText = RequestRefiner.refine("message Rahul") as RefinedRequest.AskUser
        assertEquals(MissingField.CONTENT, noText.missingField)
        assertEquals("Rahul", noText.partialRecipient)
        assertTrue(noText.question.contains("Rahul"))

        val noTarget = RequestRefiner.refine("send a message") as RefinedRequest.AskUser
        assertEquals(MissingField.TARGET, noTarget.missingField)

        val noCallTarget = RequestRefiner.refine("call") as RefinedRequest.AskUser
        assertEquals(MissingField.TARGET, noCallTarget.missingField)

        // With context hint, "say hello" asks to confirm recipient — never silently sends!
        val withHint = RequestRefiner.refine(
            "say hello",
            ConversationContextHint(lastApp = "whatsapp", lastRecipient = "Priya"),
        ) as RefinedRequest.AskUser
        assertEquals(MissingField.CONFIRM_RECIPIENT, withHint.missingField)
        assertTrue(withHint.question.contains("Priya"))

        // Combine follow-up answer into a clear fast action command
        val combined = RequestRefiner.combineClarification(noText, "Running 5 mins late")
        assertEquals("whatsapp Rahul saying Running 5 mins late", combined)
        assertNull(RequestRefiner.combineClarification(noText, "cancel"))
    }

    @Test
    fun unparseableActionRequestUsesLightModelFallback() {
        val tricky = RequestRefiner.refine("tell the guy from college I'll drop the notes tonight")
        assertTrue(tricky is RefinedRequest.NeedsLightModel)
    }

    @Test
    fun existingChatMatcherHandlesExactFuzzyMultipleAndNoMatch() {
        val inbox = listOf(
            ChatCandidate(displayName = "Rahul Sharma", username = "rahul_s", nickname = "Bhai", isExistingChat = true),
            ChatCandidate(displayName = "Amit Verma", username = "amit.v", isExistingChat = true),
            ChatCandidate(displayName = "Rahul Gupta", username = "rgupta", isExistingChat = true),
            ChatCandidate(displayName = "Rohan New", username = "rohan_new", isExistingChat = false),
        )

        // Fuzzy single match (close spelling "Ameet" -> "Amit Verma")
        val fuzzySingle = ExistingChatMatcher.matchCandidates("Ameet", inbox)
        assertTrue(fuzzySingle is ChatMatchResult.SingleMatch)
        assertEquals("Amit Verma", (fuzzySingle as ChatMatchResult.SingleMatch).candidate.displayName)

        // Nickname match
        val nickSingle = ExistingChatMatcher.matchCandidates("Bhai", inbox)
        assertTrue(nickSingle is ChatMatchResult.SingleMatch)
        assertEquals("Rahul Sharma", (nickSingle as ChatMatchResult.SingleMatch).candidate.displayName)

        // Multiple matches ("Rahul" matches both Rahul Sharma & Rahul Gupta)
        val multi = ExistingChatMatcher.matchCandidates("Rahul", inbox)
        assertTrue(multi is ChatMatchResult.MultipleMatches)
        assertEquals(2, (multi as ChatMatchResult.MultipleMatches).candidates.size)

        // Only unchatted profile exists -> ignored unless explicitly requested!
        val ignoredNew = ExistingChatMatcher.matchCandidates("Rohan New", inbox, allowNewPerson = false)
        assertTrue(ignoredNew is ChatMatchResult.NoMatch)
        assertEquals(1, (ignoredNew as ChatMatchResult.NoMatch).unchattedProfilesIgnored)

        // Explicit new person allowed
        val allowedNew = ExistingChatMatcher.matchCandidates("Rohan New", inbox, allowNewPerson = true)
        assertTrue(allowedNew is ChatMatchResult.SingleMatch)

        // Total miss -> NoMatch
        val none = ExistingChatMatcher.matchCandidates("Zaphod", inbox)
        assertTrue(none is ChatMatchResult.NoMatch)
        assertEquals(0, (none as ChatMatchResult.NoMatch).unchattedProfilesIgnored)
    }

    @Test
    fun parseInboxSeparatesExistingChatsFromSuggestedProfiles() {
        val screenJson = """
            {"package":"com.instagram.android","nodes":[
              {"id":1,"class":"TextView","text":"Rahul Sharma","clickable":true,"bounds":[0,0,10,10]},
              {"id":2,"class":"TextView","text":"More accounts","clickable":false,"bounds":[0,0,10,10]},
              {"id":3,"class":"TextView","text":"Rahul Stranger","clickable":true,"bounds":[0,0,10,10]}
            ]}
        """.trimIndent()
        val parsed = ExistingChatMatcher.parseInboxCandidatesFromScreenJson(screenJson)
        assertEquals(2, parsed.size)
        assertTrue(parsed[0].isExistingChat)
        assertFalse(parsed[1].isExistingChat)
    }

    @Test
    fun chatAliasStoreSavesFindsAndDeletes() {
        var backing: String? = null
        val store = ChatAliasStore(readRaw = { backing }, writeRaw = { backing = it }, clockMs = { 42L })
        val saved = store.saveApprovedAlias("Rahul", "com.whatsapp", "WhatsApp", "Rahul Sharma", "rahul_s")
        assertNotNull(store.findBySpokenName("rahul", "com.whatsapp"))
        assertNull(store.findBySpokenName("rahul", "com.instagram.android"))
        store.delete(saved.id)
        assertNull(store.findBySpokenName("rahul", "com.whatsapp"))
    }

    @Test
    fun parseInboxNeverPicksWhatsAppGroupProfilePictureImageView() {
        val waGroupInbox = """
            {"package":"com.whatsapp","nodes":[
              {"id":10,"class":"RelativeLayout","clickable":true,"bounds":[0,300,1080,500]},
              {"id":11,"class":"ImageView","desc":"College Friends","clickable":true,"bounds":[30,320,174,464]},
              {"id":12,"class":"TextView","text":"College Friends","clickable":false,"bounds":[210,330,760,390]},
              {"id":13,"class":"TextView","text":"10:30 AM","clickable":false,"bounds":[820,330,1040,380]},
              {"id":20,"class":"ImageView","desc":"Family Group","clickable":true,"bounds":[30,520,174,664]},
              {"id":21,"class":"TextView","text":"Family Group","clickable":true,"bounds":[210,530,760,590]}
            ]}
        """.trimIndent()
        assertTrue(ExistingChatMatcher.isLikelyAvatarNode("ImageView", "", "College Friends", listOf(30, 320, 174, 464)))
        assertFalse(ExistingChatMatcher.isLikelyAvatarNode("TextView", "College Friends", "", listOf(210, 330, 760, 390)))

        val candidates = ExistingChatMatcher.parseInboxCandidatesFromScreenJson(waGroupInbox)
        // Must contain ONLY the two group chats (timestamp skipped, avatar ImageViews NEVER picked!)
        assertEquals(2, candidates.size)
        val college = candidates.first { it.displayName == "College Friends" }
        assertEquals(10, college.nodeId) // Wide chat row container, NOT avatar id=11!
        val family = candidates.first { it.displayName == "Family Group" }
        assertEquals(21, family.nodeId) // Clickable title TextView, NOT avatar id=20!

        // Verify matching by fuzzy/partial group name selects the row container, never the photo icon
        val match = ExistingChatMatcher.matchCandidates("College Friends", candidates)
        assertTrue(match is ChatMatchResult.SingleMatch)
        assertEquals(10, (match as ChatMatchResult.SingleMatch).candidate.nodeId)

        // Verify WhatsApp group screen verification works with empty phone digits
        val groupChatScreen = """
            {"package":"com.whatsapp","nodes":[
              {"id":1,"class":"TextView","text":"College Friends","bounds":[120,80,700,150]},
              {"id":2,"class":"EditText","text":"Meeting at 5pm","editable":true,"bounds":[100,2000,900,2120]}
            ]}
        """.trimIndent()
        assertTrue(com.sarthi.app.fastactions.FastActionLinks.verifyWhatsAppChatScreen(groupChatScreen, "College Friends", "", "Meeting at 5pm"))
        assertFalse(com.sarthi.app.fastactions.FastActionLinks.verifyWhatsAppChatScreen(groupChatScreen, "Office Group", "", "Meeting at 5pm"))
        assertFalse(com.sarthi.app.fastactions.FastActionLinks.verifyWhatsAppChatScreen(groupChatScreen, "College Friends", "", "Different text"))

        // Step-by-step agent prompt explicitly warns against tapping WhatsApp group avatars
        assertTrue(com.sarthi.app.agent.TaskRunner.SYSTEM_PROMPT.contains("NEVER tap an ImageView"))
    }

    @Test
    fun parseInboxHandlesChannelsFilterChipAndTitleBesideAvatarWithoutRowContainer() {
        val screenJson = """
            {"package":"com.whatsapp","nodes":[
              {"id":1,"class":"TextView","text":"Channels","clickable":false,"bounds":[20,180,220,240]},
              {"id":2,"class":"ImageView","desc":"Accounts Team","clickable":true,"bounds":[30,300,174,444]},
              {"id":3,"class":"TextView","text":"Accounts Team","clickable":false,"bounds":[210,310,760,370]},
              {"id":4,"class":"TextView","text":"Contacts on WhatsApp","clickable":false,"bounds":[20,500,500,550]},
              {"id":5,"class":"TextView","text":"New Stranger","clickable":true,"bounds":[210,580,760,640]}
            ]}
        """.trimIndent()
        val parsed = ExistingChatMatcher.parseInboxCandidatesFromScreenJson(screenJson)
        // "Accounts Team" MUST be found as an existing chat with TextView id=3 (NOT avatar id=2!),
        // unaffected by the "Channels" chip above it.
        val accounts = parsed.firstOrNull { it.displayName == "Accounts Team" }
        assertNotNull(accounts)
        assertTrue(accounts!!.isExistingChat)
        assertEquals(3, accounts.nodeId)
        // "New Stranger" under "Contacts on WhatsApp" stays non-existing.
        val stranger = parsed.firstOrNull { it.displayName == "New Stranger" }
        assertNotNull(stranger)
        assertFalse(stranger!!.isExistingChat)
    }
}
