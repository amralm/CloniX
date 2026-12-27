# AGENTS.md — Rules for AI Agents Working in POX-project/CloniX

## 0. دستور الوكيل الفرعي الباحث — المصدر الموحّد للحقيقة والتنفيذ الإلزامي لجميع وكلاء الفريق (Unified Web Researcher SSOT Constitution)

### أ) النص التأسيسي الحرفي للمالك (محفوظ بالحرف دون حذف أو تعديل أي حرف)

> 4 وهو لم تذكره وهو اهم ما في المهمه هو اطلاق وكيل البحث عبر الانترنت الباحث الذي يقوم بتغذيتك اثناء المهمه من اولها الى اخرها من اراء الناس والمطوين وكبار المهندسين وكل الطبقات البشريه على الانترنت والاساليب وتثبيت بروتوكول الباحث في ملفات التعليمات ليصبح دستورا لجميع وكلاء الذكاء الاصطناعي الذين يعملون على المشروع الفريق يعمل على مستودع جيت هاب وهو الوكيل الفرعي الباحث مصدر الحقيقه للتعلم الموحد والاساس الذي تقوم عليه اي مهمه حيث لا يقتصر بحثه على الامور السطحيه فقط بل عمليات اللوجيك والواجهات ui ux واحدث المعايير الحاليه لهذه السنه وعيوب ومميزات كل تعديل يتم وضعه وتحذيرات ومشاكل الناس من اي مهمه يتم طلبها منك و التلم من قوالب جاهزه حاصلاه على اعجاب ناس كثير يتم اخذها وتظبيطها على مقاسنا في المشروع حيث سيصبح هذا الاسلوب هو ال sorce of truth مصدر الحقيقه الموحد لاسلوب الشغل وهو اخذ ما هو متكامل على الانترنت بدلا من البدء من الصفر حيث ان هذا النص التلقيني الذي ارسله لك ارجو منك كتابته كما هو امامي الان دون تجاهل حرف منه وتجاهل اي حرف يعني ان المهمه لاغيه وفاشله ستقوم بكتابه كل كلامي مع اقتراحات تحسينيه لهذا النص التلقيني قبل تثبيته كمصدر حقيقه موحد لنظام تنفيذ المهام لدى الفريق من هنا فصاعدا دون ارساله مجددا لك سيثبت رغما عنك
>
> - +
> - ومع امكانيه تحديث هذا شهريا  و ثانويه مش بتم تثبيته   ل هذه السنه او الشهر دا بس يتم تحديث تلقائي  ل كل شهر و كل سنه تمام  
> -   و تحديث البحث يوما حسب الترندات اليوميه في مصر    في اليوم اللي بيتم فيه التجميع  

### ب) البروتوكول الهندسي التنفيذي المُحسَّن والمُلزِم لكل وكيل ذكاء اصطناعي

1. **الصلاحية الزمنية الديناميكية التلقائية (يومياً / شهرياً / سنوياً — Zero Frozen Dates):** يُمنع تثبيت رقم سنة أو شهر ثابت؛ يلتزم كل وكيل باستنتاج التاريخ الحالي ديناميكياً وقت التنفيذ (`Current Day` بتوقيت القاهرة `Africa/Cairo`، و`Current Month`، و`Current Year`) لتتجدد المعايير والبحث تلقائياً كل يوم وكل شهر وكل سنة.
2. **دورة حياة الباحث الإلزامية (`Start -> Design -> Build -> Verify`):** إطلاق البحث الحي عبر الإنترنت لتغذية المهمة من أولها إلى آخرها بآراء المستخدمين والمطورين وكبار المهندسين، وعمق الـ `Logic` والـ `UI/UX`، وتبنّي القوالب الجاهزة الموثّقة عالية الإعجاب وتطويعها لمقاس المشروع (`Adopt & Tailor`) بدل البدء من الصفر، مع حصر المميزات والعيوب وتحذيرات الناس قبل التنفيذ.
3. **بوابة التوافق والأمان:** إخضاع أي حل مستلهم من الإنترنت لمعايير الأمان وعزل المساحات وعدم وضع قوائم ثابتة `hardcoded` أو تسريب أسرار، كدستور إجباري دائم لكل وكلاء الفريق دون الحاجة لإعادة إرساله.

---

## 1. Semantic Versioning & Release Mandate (Organization-Wide Standard)

All agents working across POX-project repositories must strictly adhere to Semantic Versioning (`MAJOR.MINOR.PATCH`):

1. **PATCH (`x.x.Z` — Last Digit):**
   - Increment for every minor fix, bug resolution, small addition, code hardening, or incremental test/documentation improvement.
2. **MINOR (`x.Y.0` — Middle Digit):**
   - Increment for moderate feature additions, functional enhancements, new controls/screens, or backward-compatible subsystem extensions. Resets PATCH to 0.
3. **MAJOR (`X.0.0` — First Digit):**
   - Increment for major releases, comprehensive rewrites, architectural overhauls, substantial multi-feature milestones, or breaking changes. Resets MINOR and PATCH to 0.

### Release Formatting & Documentation Standard
Every release published across the organization **must** follow a unified, crystal-clear markdown structure to make navigation intuitive and fast for end users:
- **Header Metadata Table / Badges:** Full specification of supported Android versions, kernel targets, SoC/hardware codenames, ABI architectures (`arm64-v8a`, `armeabi-v7a`), and minimum API levels.
- **Executive Overview:** High-level summary of what this build provides.
- **Detailed Itemized Changelog:** Categorized breakdown (New Features, Improvements, Fixes, Architecture Refactors) derived strictly from the verified commit history.
- **Maintainers & Contributors:** Explicit attribution of authors and maintainers.
- **Cryptographic Verification & Verified Artifacts:** SHA-256 checksums, exact file sizes, and direct links to verified build artifacts (APKs, boot/recovery images, flashable ZIPs, CLI binaries, or build logs).

### Retroactive Compliance for Historical Releases
- If pre-existing or legacy releases are found in any repository, agents must inspect and edit them to bring their release notes and metadata into compliance with the unified standard.
- Old releases must clearly document their supported versions, target devices, changelog, and maintainers so users can seamlessly browse release history.

### Initiating Fresh Builds
- When a new tag is created or code/workflow fixes are implemented, agents must initiate fresh build workflows (via GitHub Actions `workflow_dispatch` or push triggers) and verify that the artifacts are produced, tested, and attached to the release.
- A release is never considered complete until verified artifacts with cryptographic checksums are attached or accounted for.

---

## 2. Deep Commit & Architecture Understanding

- **Inspect Before Touching:** Agents must deeply inspect commit logs (`git log -p`, branch topologies, commit messages, and architectural blueprints) before modifying any code.
- **Multi-Instance Isolation Safety:** For `CloniX`, understand Android user space isolation, multi-user profile boundaries (`pm create-user`), package sandboxing, and Android 8-15 IPC proxying before touching application engine internals.
- **Build Task Execution & Active Communication:** Agents must relaunch build tasks to verify changes across projects, reporting clearly on every project what is being done.
