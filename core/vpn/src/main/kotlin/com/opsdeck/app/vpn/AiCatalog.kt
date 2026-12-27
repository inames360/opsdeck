package com.opsdeck.app.vpn

/** The AI apps and sites OpsDeck knows. The added package names were checked against Google Play. */
internal object AiCatalog {
    // Keep "com.openai.chatgpt" ahead of "com.anthropic.claude" to preserve stable preset order.
    val APPS: List<String> = listOf(
        // Frontier AI Assistants & Companions
        "com.openai.chatgpt",                             // ChatGPT (OpenAI)
        "com.openai.sora",                                // Sora (OpenAI)
        "com.anthropic.claude",                           // Claude (Anthropic)
        "com.anthropic.aibo",                             // Claude Duet (Anthropic)
        "com.google.android.apps.bard",                   // Google Gemini
        "com.google.android.apps.labs.language.tailwind", // NotebookLM / Gemini Notebook
        "com.google.android.apps.labs.whisk",             // Google Flow / Whisk
        "com.google.android.apps.antigravity",            // Google Antigravity
        "ai.x.grok",                                      // Grok (xAI)
        "ai.perplexity.app.android",                      // Perplexity
        "ai.perplexity.app",                              // Perplexity (alt store ID)
        "ai.perplexity.comet",                            // Perplexity Comet
        "com.microsoft.copilot",                          // Microsoft Copilot
        "com.microsoft.office.officehubrow",              // Microsoft 365 Copilot
        "ai.mistral.chat",                                // Mistral Vibe / Le Chat
        "com.facebook.stella",                            // Meta AI
        "ai.inflection.pi",                               // Pi AI
        // AI Agents, Research & Coding
        "tech.butterfly.app",                             // Manus AI Agent
        "ai.mainfunc.genspark",                           // Genspark AI Workspace
        "com.poe.android",                                // Poe (Multi-model AI)
        "com.replit.app",                                 // Replit AI Agent
        "com.github.android",                             // GitHub (Copilot mobile)
        "ai.character.app",                               // Character.AI
        "com.you.browser",                                // You.com
        "app.gamma.mobile",                               // Gamma
        "com.aisense.otter",                              // Otter.ai
        "com.selabs.speak",                               // Speak AI
        // Generative Voice, Video & Music AI
        "io.elevenlabs.coreapp",                          // ElevenLabs
        "com.suno.android",                               // Suno AI
        "com.heygen.app",                                 // HeyGen
        "kling.ai.video.chat",                            // Kling AI
        "ai.hailuo.video",                                // Hailuo AI
        // Assistants
        "com.facebook.aura", "me.proton.android.lumo", "com.ai.venice", "com.abacusai.chatllm", "ai.qwenlm.chat.android",
        "com.larus.wolf", "xyz.chatboxapp.chatbox", "co.podzim.boltaimobile", "im.monica.app.monica", "ai.sider.ChatGPT.android",
        "com.foyer.merlin", "com.getliner.liner", "ai.chat.gpt.bot", "com.scaleup.chatai", "ai.chat.app", "com.codeway.chatapp",
        "ai.app.ai", "co.appnation.geniechat", "com.pineai.app.release", "com.brainlogic.zapia", "ai.ninjatech.mobile",
        "com.google.android.apps.agentspace", "com.google.ai.edge.gallery",
        // Agents, coding and research
        "ai.manus.agents", "ai.cognition.devin", "dev.lovable.build", "com.base44.android", "com.vibecodeapp.app",
        "com.t3tools.t3code", "com.taskade.mobile", "app.consensus.android",
        // Companions
        "ai.replika.app", "com.Beauchamp.Messenger.external", "com.weaver.app.prod", "com.flow.mobile", "com.hiwaifu.app",
        "ai.botify.app", "com.roleplai.app", "bot.touchkin", "xyz.slingshot.ashley.app",
        // Pictures and video
        "com.runwayml.prod", "com.adobe.firefly", "ai.leonardo.leonardo", "ai.recraft", "com.spellbrush.nijijourney",
        "com.womboai.wombodream", "com.vyroai.aiart", "io.mewtant.pixaiart", "com.lemon.dreamina", "com.pixverseai.pixverse",
        "com.vidu.oversea", "com.deidentification.studio", "io.invideo.ai",
        "com.nocap.captions", "com.bigwinepot.nwdn.international", "com.lensa.app", "com.photoroom.app", "com.gencraftandroid",
        "ai.aiart.aiartgenerator.creart",
        // Voice, notes and writing
        "com.cliffweitzman.speechify2", "ai.fireflies.mobile", "ai.granola", "ai.plaud.android.plaud", "com.langogo.transcribe",
        "com.read.ai", "ai.turbolearn", "com.wispr.flowapp", "com.grammarly.android.keyboard", "com.quillbot.mobile",
        "com.deepl.mobiletranslator",
        // Learning
        "com.education.android.h.intelligence", "com.qianfan.aihomework", "com.microblink.photomath", "ai.praktika.android",
        "com.loora.app", "ai.talkpal", "us.nobarriers.elsa", "com.brilian.studyx.student",
        "com.solvely.photo.math.solver.calculator.ai",
        // OAuth & Play Integrity runtime (needed for app sign-in when Google services are blocked)
        "com.google.android.gms"
    ).distinct()

    /** AI sites that the AI category of the bundled site database does not have. */
    val SITES: List<String> = listOf(
        "abacus.ai", "ampcode.com", "augmentcode.com", "base44.com", "beautiful.ai", "bfl.ai", "bolt.new", "boltai.com",
        "botify.ai", "captions.ai", "chai-research.com", "character.ai", "chatboxai.app", "chatpdf.com", "civitai.com",
        "cognition.ai", "consensus.app", "copy.ai", "craiyon.com", "d-id.com", "deepinfra.com", "deepl.com", "descript.com",
        "dream.ai", "dreamina.capcut.com", "elicit.com", "elsaspeak.com", "emergent.sh", "emochi.com", "exa.ai", "factory.ai",
        "fal.ai", "fathom.video", "firecrawl.dev", "fireflies.ai", "firefly.adobe.com", "fireworks.ai", "gamma.app",
        "gauthmath.com", "gencraft.com", "genspark.ai", "getmerlin.in", "grammarly.com", "granola.ai", "hailuoai.video",
        "hedra.com", "heygen.com", "higgsfield.ai", "hiwaifu.com", "ideogram.ai", "imagine.art", "inflection.ai", "invideo.io",
        "jenni.ai", "khanmigo.ai", "krea.ai", "lambda.ai", "leonardo.ai", "lexica.art", "lindy.ai", "liner.com", "llamaindex.ai",
        "lmarena.ai", "loora.ai", "lovable.app", "lovable.dev", "lumalabs.ai", "lumo.proton.me", "modal.com", "monica.im",
        "murf.ai", "napkin.ai", "nijijourney.com", "ninjatech.ai", "notta.ai", "opus.pro", "otter.ai", "phind.com",
        "photomath.com", "photoroom.com", "pi.ai", "pika.art", "pinecone.io", "pixai.art", "pixverse.ai", "plaud.ai",
        "playground.com", "praktika.ai", "questionai.com", "quillbot.com", "read.ai", "recraft.ai", "relevanceai.com",
        "remini.ai", "replicate.com", "replika.com", "replit.app", "replit.com", "replit.dev", "retellai.com", "roleplai.app",
        "rork.com", "runpod.io", "runwayml.com", "rytr.me", "scispace.com", "solvely.ai", "sourcegraph.com", "speak.com",
        "speechify.com", "stability.ai", "stackblitz.com", "studyx.ai", "suno.ai", "suno.com", "synthesia.io", "t3.chat",
        "talkie-ai.com", "talkpal.ai", "taskade.com", "tavily.com", "together.ai", "turbo.ai", "typingmind.com",
        "udio.com", "v0.app", "v0.dev", "vapi.ai", "vast.ai", "venice.ai", "vibecodeapp.com", "vidu.com", "viggle.ai", "wandb.ai",
        "warp.dev", "wisprflow.ai", "wombo.ai", "writesonic.com", "wysa.com", "you.com", "zapia.com", "zed.dev",
        // Newer addresses of the services above, and a few more
        "runway.com", "cognition.com", "factory.com", "lambda.com", "loora.com", "klingai.com", "kling.ai", "playgroundai.com",
        "characterai.io", "cue.im", "t3.codes", "pine.im", "mirage.app", "elsanow.io"
    )
}
