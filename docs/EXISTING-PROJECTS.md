# Existing Android Keyboard Projects Research

Research conducted to find existing projects with similar goals to McPhee Keyboard.

## Summary

**Key Finding**: There are several high-quality open-source Android keyboards, and one notable AI-enhanced fork (LeanType/HeliboardL) that closely aligns with our LLM integration goals. However, none fully match our specific combination of deep paste history + configurable LLM buttons + personal spell check.

---

## Major Open Source Keyboards

### 1. FlorisBoard (7,981 stars)
**URL**: https://github.com/florisboard/florisboard

The most popular open-source Android keyboard. Modern, privacy-focused.

**Relevant Features**:
- Integrated clipboard manager/history
- Advanced theming and customization
- Extension support (addon ecosystem)
- Emoji keyboard with history

**Missing (for us)**:
- No LLM integration
- No configurable AI actions
- Word suggestions still in development (v0.6 goal)

**Architecture Notes**:
- Kotlin-based, modern codebase
- Extension system we could potentially learn from
- Active development, large community

---

### 2. HeliBoard (4,557 stars)
**URL**: https://github.com/Helium314/HeliBoard

Fork of AOSP/OpenBoard. Privacy-first (no internet permission).

**Relevant Features**:
- **Clipboard history** (built-in)
- Dictionary suggestions and spell check
- Glide typing (requires external library)
- One-handed mode, split keyboard
- Backup/restore settings

**Missing (for us)**:
- No LLM/AI features (by design - offline only)

**Architecture Notes**:
- Based on AOSP LatinIME
- Mature, well-tested codebase
- Could be a reference for clipboard implementation

---

### 3. LeanType / HeliboardL (129 stars) - HIGHLY RELEVANT
**URL**: https://github.com/LeanBitLab/HeliboardL

Fork of HeliBoard that adds AI features. **This is the closest to our goals**.

**Features That Match Our Vision**:
- **Multi-Provider AI**: Gemini, Groq, OpenAI-compatible APIs
- **Offline AI**: On-device proofreading using ONNX models
- **AI Translation**: Translate selected text directly
- **Custom AI Keys**: Assign custom prompts to 10 toolbar keys
- **Clipboard Search**: Search clipboard history from toolbar

**Build Variants**:
- Standard (opt-in AI)
- Offline (no network, local models only)
- Offline Lite (no AI, minimal)

**What We Can Learn**:
- Their multi-provider architecture
- How they handle custom AI key prompts
- Clipboard search implementation
- Offline model loading approach

**Differences from Our Plan**:
- They fork HeliBoard (AOSP-based), we're building fresh
- Their prompts are pre-set categories, we want user-defined outer prompts
- They focus on proofreading/translation, we want more general LLM actions

---

### 4. AnySoftKeyboard (3,225 stars)
**URL**: https://github.com/AnySoftKeyboard/AnySoftKeyboard

Long-running project, supports Android 2.1+.

**Features**:
- Multiple language layouts
- Gesture typing
- Themes and customization
- Extension support for languages

**Missing**:
- No clipboard history
- No AI features
- Older codebase

---

### 5. FUTO Keyboard (2,065 stars)
**URL**: https://github.com/futo-org/android-keyboard
**Source**: https://gitlab.futo.org/keyboard/latinime

From FUTO (privacy-focused tech org). GitHub is just issue tracker.

**Features**:
- Voice input with on-device Whisper
- Privacy-focused
- Swipe typing

**Notes**:
- Main development on GitLab, not GitHub
- Interesting for voice input if we want that later

---

### 6. Simple Keyboard (1,490 stars)
**URL**: https://github.com/rkkr/simple-keyboard

Minimalist keyboard (<1MB).

**Features**:
- Minimal permissions (only Vibrate)
- Number row, adjustable height
- Swipe space to move cursor
- Delete swipe

**Explicitly No**:
- Emojis, GIFs
- Spell checker
- Swipe typing

**Useful For**:
- Example of truly minimal keyboard
- Clean, small codebase to reference

---

### 7. Thumb-Key (1,389 stars)
**URL**: https://github.com/dessalines/thumb-key

Different input paradigm - designed for thumb typing.

**Not directly relevant** but interesting alternative input method.

---

### 8. KryptEY (828 stars)
**URL**: https://github.com/amnesica/KryptEY

E2E encrypted messaging keyboard.

**Interesting For**:
- Secure text handling patterns
- Encryption integration ideas (if needed later)

---

## AI/LLM-Specific Keyboard Projects

### KeyboardGPT (35 stars)
**URL**: https://github.com/bOsowski/KeyboardGPT

"Intelligent Android Keyboard: Utilising OpenAI's LLM API for context-aware text suggestions and customisable prompts"

**Directly Relevant**:
- OpenAI integration in Android keyboard
- Custom prompts concept

**Status**: Smaller project, may have useful code snippets.

---

### whisper-to-input (111 stars)
**URL**: https://github.com/j3soon/whisper-to-input

Android keyboard using OpenAI Whisper for speech-to-text.

**Relevant For**:
- Voice input integration pattern
- Shows how to integrate external AI service into IME

---

### Celery-AI (22 stars)
**URL**: https://github.com/ortegaalfredo/celery-ai

Desktop tool (Linux/Mac/Windows) that hooks keyboard for OpenAI integration.

**Concept**: Press hotkey, type query, it replaces with AI response.

**Not Android** but similar concept to our LLM buttons.

---

## Clipboard Manager Apps (Non-Keyboard)

There are many standalone clipboard manager apps on Android, but integrating clipboard history directly into the keyboard (like HeliBoard and FlorisBoard do) is the approach we want.

---

## Key Takeaways for McPhee Keyboard

### What's Already Been Done Well
1. **Clipboard history in keyboard**: HeliBoard, FlorisBoard have this
2. **AI proofreading/translation**: LeanType has comprehensive implementation
3. **Custom themes/layouts**: Most major keyboards support this
4. **Offline operation**: HeliBoard proves 100% offline is possible

### What's Less Common
1. **Configurable LLM action buttons with user-defined prompts** - LeanType has 10 keys but more limited prompt customization
2. **Local LLM server support** (llamafile/Ollama) - Not found in existing keyboards
3. **Deep paste history with categories, pins, search** - FlorisBoard and LeanType have basic versions

### Our Unique Value Proposition
1. **Full prompt control**: Not just "fix grammar" but custom outer prompts
2. **Local-first LLM**: Support for llamafile on local network (privacy + free)
3. **Combined features**: Paste history + LLM + spell check in one, not a HeliBoard fork

### Code/Architecture to Study
1. **LeanType** - Multi-provider AI setup, custom key prompts
2. **FlorisBoard** - Clipboard manager, extension system
3. **HeliBoard** - Clipboard history, offline design
4. **Simple Keyboard** - Minimal clean implementation

---

## Recommendations

### Short Term
- Review LeanType's AI integration code for patterns
- Study HeliBoard's clipboard implementation
- Keep our simpler architecture but borrow proven patterns

### Medium Term
- Consider whether to fork HeliBoard vs build fresh
  - Forking: faster to working keyboard, but AOSP baggage
  - Fresh: cleaner code, exactly what we want, more work

### Long Term
- Could contribute back to open source community
- Potential to become "LeanType but with more prompt freedom"

---

## Links for Further Research

- FlorisBoard Wiki: https://github.com/florisboard/florisboard/wiki
- HeliBoard Wiki: https://github.com/Helium314/HeliBoard/wiki
- LeanType Features: https://github.com/LeanBitLab/HeliboardL/blob/main/docs/FEATURES.md
- AOSP LatinIME: https://android.googlesource.com/platform/packages/inputmethods/LatinIME/
