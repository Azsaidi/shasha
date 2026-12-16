# Shasha on the App Store

Everything to paste into App Store Connect (appstoreconnect.apple.com → Apps → Shasha).
Screenshots: `store/app-store/screenshots/` (iPhone 6.9", 1320×2868) and
`store/app-store/screenshots-ipad/` (iPad 13", 2064×2752); in Arabic `screenshots-ar/` and
`screenshots-ipad-ar/`. To change them, edit
`store/app-store/screenshots.html` and run `node store/make-screenshots.mjs`.

---

## App information

| Field | Value |
|---|---|
| Name (30) | **Shasha IPTV** |
| Subtitle (30) | **Live TV, films and series** |
| Bundle ID | com.azsaidi.shasha |
| Primary category | Entertainment |
| Secondary category | Photo & Video |
| Content rights | "Does your app contain, show or access third-party content?" → **Yes**, and tick that you have the rights: the app has no content of its own and only plays the playlist the user signs in with. |
| Age rating | Answer **None** to every content question, **No** to unrestricted web access, gambling, contests, user-generated content and messaging. (Adult categories are hidden by default.) If Apple asks for a higher rating, choose 18+. |
| Price | Free, all countries |
| Support URL | https://azsaidi.github.io/shasha/ |
| Privacy Policy URL | https://azsaidi.github.io/shasha/privacy.html |
| Marketing URL | (leave empty) |
| Copyright | 2026 Your developer name, as shown on your Apple developer account |
| Support email (in the app, on the support page and the privacy page) | support.shasha@gmail.com |

## Version 1.1.0

**Promotional text (170)**

> Skip intros, recaps and credits, watch four channels at once, and pick up where you left off on your phone, iPad and TV.

**Description**

> Shasha is a clean, fast player for the IPTV playlist you already have. Sign in with your provider's Xtream Codes details or paste an M3U link, and your live channels, films and series are laid out like a proper streaming app.
>
> Shasha doesn't come with any channels, films or series. You need a subscription from an IPTV provider.
>
> HOME
> • Continue watching, right where you stopped
> • Your favourite channels, films and series
> • Recently added films and series
> • Choose and arrange the rows you want
>
> FILMS AND SERIES
> • Plot, rating, genres and trailer
> • The cast with photos and who they play
> • Seasons and episodes, with what you've watched marked
> • One button to resume or play the next episode
>
> SKIP THE BORING BITS
> • Skip the intro, the recap, or both in one tap
> • The next episode is ready when the credits start
> • Optionally skip intros and recaps automatically
> • Films you stop during the end credits count as watched
>
> LIVE TV
> • Channels by category, with search and favourites
> • Split screen: watch up to four channels at once
> • Picture in picture, sleep timer, audio and subtitle tracks
> • Clearer sound mode for dialogue
>
> DOWNLOADS
> • Download films, episodes or whole seasons
> • Watch offline on a plane or on the road
>
> ONE ACCOUNT, EVERY SCREEN
> • An optional Shasha account keeps your playlists, favourites and progress in step on iPhone, iPad and your TV
> • Sign a TV in by scanning the code on it with your phone
> • Delete your account at any time from the app
>
> IN YOUR LANGUAGE
> • English and Arabic
> • Translate film and series descriptions, and titles too if you like
>
> No ads. No tracking.

**Keywords (100)**

```
xtream,m3u,player,live tv,channels,films,movies,series,streaming,playlist,watch,episodes,arabic,tv
```

**What's New in This Version**

> First release on the App Store.

## Arabic localisation (App Store Connect → language menu "English (U.K.)" at the top right → Add Arabic)

| Field | Value |
|---|---|
| Name (30) | **شاشة IPTV** |
| Subtitle (30) | **بث مباشر وأفلام ومسلسلات** |
| Privacy Policy URL | https://azsaidi.github.io/shasha/privacy-ar.html |
| Support URL | https://azsaidi.github.io/shasha/index-ar.html |
| Screenshots | `store/app-store/screenshots-ar/` (iPhone) and `store/app-store/screenshots-ipad-ar/` (iPad) |
| Promotional text (170) | تخطَّ المقدمات والملخصات والشارات، وشاهد أربع قنوات معًا، وأكمل من حيث توقفت على هاتفك وiPad والتلفاز. |
| Keywords (100) | `xtream,m3u,مشغل,قنوات,بث مباشر,أفلام,مسلسلات,حلقات,قائمة تشغيل,مشاهدة,تلفاز,ايبي تي في,عربي,تلفزيون` |
| What's New | تطبيق شاشة الآن على App Store. |

Description (Arabic):

> شاشة مشغّل أنيق وسريع لقائمة IPTV التي لديك بالفعل. سجّل الدخول ببيانات Xtream Codes من مزوّدك أو الصق رابط M3U، فتظهر قنواتك المباشرة وأفلامك ومسلسلاتك مرتّبة كما في تطبيقات البث.
>
> لا يأتي شاشة بأي قنوات أو أفلام أو مسلسلات، وتحتاج إلى اشتراك من مزوّد IPTV.
>
> الرئيسية
> • أكمل المشاهدة من حيث توقفت
> • قنواتك وأفلامك ومسلسلاتك المفضلة
> • أحدث الأفلام والمسلسلات المضافة
> • اختر الصفوف التي تريدها ورتّبها كما تحب
>
> الأفلام والمسلسلات
> • القصة والتقييم والتصنيف والإعلان
> • طاقم العمل بصورهم والأدوار التي يؤدّونها
> • المواسم والحلقات، مع تمييز ما شاهدته
> • زر واحد لإكمال المشاهدة أو تشغيل الحلقة التالية
>
> تخطَّ ما لا يهمّك
> • تخطَّ المقدمة أو الملخص أو كليهما بضغطة واحدة
> • الحلقة التالية جاهزة عند بدء شارة النهاية
> • تخطٍّ تلقائي للمقدمات والملخصات إن أردت
> • الأفلام التي توقفها أثناء شارة النهاية تُحسب مُشاهَدة
>
> البث المباشر
> • القنوات حسب الفئة، مع البحث والمفضلة
> • شاشة مقسّمة: شاهد حتى أربع قنوات معًا
> • صورة داخل صورة، ومؤقّت النوم، ومسارات الصوت والترجمة
> • وضع صوت أوضح للحوار
>
> التنزيلات
> • نزّل الأفلام والحلقات أو مواسم كاملة
> • شاهد دون إنترنت في الطائرة أو في الطريق
>
> حساب واحد لكل الشاشات
> • حساب شاشة اختياري يُبقي قوائمك ومفضلتك وتقدّمك متطابقة على iPhone وiPad والتلفاز
> • سجّل الدخول على التلفاز بمسح الرمز الظاهر عليه بهاتفك
> • احذف حسابك في أي وقت من داخل التطبيق
>
> بلغتك
> • العربية والإنجليزية
> • ترجمة أوصاف الأفلام والمسلسلات، وعناوينها أيضًا إن أردت
>
> بلا إعلانات. بلا تتبّع.

---|---|
| Name | **شاشة** or **Shasha** |
| Subtitle | **البث المباشر والأفلام والمسلسلات** |
| Privacy Policy URL (App Information, Arabic) | https://azsaidi.github.io/shasha/privacy-ar.html |
| Support URL (Arabic version page) | https://azsaidi.github.io/shasha/index-ar.html |
| Promotional text | تخطَّ المقدمات والملخصات والشارات، وشاهد أربع قنوات معًا، وأكمل من حيث توقفت على هاتفك وiPad والتلفاز. |
| Keywords | `iptv,xtream,m3u,مشغل,قنوات,بث مباشر,أفلام,مسلسلات,حلقات,قائمة تشغيل,مشاهدة,تلفاز` |

Description (Arabic):

> شاشة مشغّل أنيق وسريع لقائمة IPTV التي لديك. سجّل الدخول ببيانات Xtream Codes من مزوّد الخدمة أو الصق رابط M3U، فتظهر قنواتك وأفلامك ومسلسلاتك كما في تطبيقات البث.
>
> لا يأتي التطبيق بأي قنوات أو أفلام أو مسلسلات، وتحتاج إلى اشتراك من مزوّد IPTV.
>
> • أكمل المشاهدة من حيث توقفت، ومفضلتك، وأحدث الإضافات
> • القصة والتقييم والإعلان، وطاقم العمل بصورهم وأدوارهم
> • تخطَّ المقدمة أو الملخص أو كليهما بضغطة، والحلقة التالية جاهزة عند بدء الشارة
> • القنوات حسب الفئة، وشاشة مقسّمة لأربع قنوات، وصورة داخل صورة
> • نزّل الأفلام والحلقات والمواسم للمشاهدة دون إنترنت
> • حساب شاشة اختياري يزامن قوائمك ومفضلتك وتقدّمك بين الهاتف وiPad والتلفاز
> • بالعربية والإنجليزية، مع ترجمة الأوصاف
>
> بلا إعلانات وبلا تتبّع.

---

## App Privacy (App Store Connect → App Privacy → Get Started)

"Do you or your third-party partners collect data from this app?" → **Yes**. Then tick:

| Data type | Linked to the user | Used for tracking | Purpose |
|---|---|---|---|
| Contact Info → **Email Address** | Yes | No | App Functionality |
| User Content → **Other User Content** (playlist details, favourites) | Yes | No | App Functionality |
| Usage Data → **Product Interaction** (watch history and progress) | Yes | No | App Functionality |

Only when someone creates the optional Shasha account. Nothing else: no location, no
identifiers for advertising, no analytics, no crash reporting. These match the privacy manifest
in the app (`ios/Shasha/Resources/PrivacyInfo.xcprivacy`).

## App Review information

| Field | Value |
|---|---|
| Sign-in required | **Yes**. User name **demo**, password **shasha**; the server address goes in the notes below (it's the third field on the sign-in screen). |
| Contact | Your name and phone; email **support.shasha@gmail.com** |

**Notes for the reviewer** (paste as is, then add the demo details):

> Shasha is a media player for IPTV services the user already subscribes to. It contains no
> channels, films or series and doesn't sell or link to any IPTV service. The user signs in with
> the Xtream Codes details (server, username, password) or the M3U link their provider gave them.
>
> To try it, sign in on the first screen with this demo playlist, which only holds freely
> licensed content (paste the server into "URL, domain or server"):
> Server: https://lrxiwqbwarfczjcimjto.supabase.co/functions/v1/xtream-demo
> Username: demo
> Password: shasha
>
> It has four Blender Foundation open movies (CC BY), the same four as a series, and four public
> test streams as live channels.
>
> The Shasha account (person button at the top right of Home) is optional. It syncs playlists,
> favourites and progress between the user's devices and can be deleted from that screen
> ("Delete Shasha account").
>
> Downloads only save streams from the user's own provider, for offline viewing inside the app.
> Intro, recap and credits times come from public databases (TheIntroDB, PublicMetaDB, SkipDB),
> cast details from Wikidata and TVmaze.

## Export compliance

Nothing to answer: the app declares `ITSAppUsesNonExemptEncryption = NO`.
