# DESIGN_SYSTEM.md — HESABATI Emerald Premium

## Brand & Identity
- **App Name**: حساباتي | HESABATI
- **Tagline**: أموالك تحت سيطرتك.
- **Typography**: Bundled `IBM Plex Sans Arabic` (`res/font/ibm_plex_sans_arabic.ttf`) for clear Arabic readability and balanced BiDi numbers (`LayoutDirection.Ltr` wrappers for amounts).
- **Custom Adaptive Launcher Icon**: Deep Emerald `#103E35` background + stylized Emerald/Gold wallet & accounting scales foreground inside Android's 66dp safe zone across all densities (`mdpi`–`xxxhdpi` + `anydpi-v26`).

## Color Tokens
### Light Mode (Default)
- Primary: `#103E35` (Deep Emerald)
- Primary Container / Accent: `#16856C` (Vibrant Emerald)
- Secondary / Luxury Gold: `#D5B36D`
- Background: `#F8F7F3` (Warm Ivory)
- Surface / Card: `#FFFFFF`
- Text Primary: `#172622`
- Text Secondary: `#677671`
- Semantic: Income `#16856C`, Expense `#CB4646`, Warning `#BA852A`, Transfer `#397CC0`

### Dark Mode (Dedicated Non-Pure-Black Palette)
- Background: `#0B1512`, Surface: `#13231E`, Surface Variant: `#1B312A`
- Primary: `#39B596`, Secondary: `#DFC17F`
- Text Primary: `#EFF4F2`, Text Secondary: `#9EB1AA`

## Layout & Accessibility
- 100% Arabic RTL (`android:supportsRtl="true"`).
- Edge-to-edge (`enableEdgeToEdge()`) with `WindowInsets.safeDrawing`.
- Minimum 48dp touch targets and explicit `contentDescription` + Compose `testTag` on primary controls.
- Adaptive shell: 5-tab bottom `NavigationBar` on phones (`< 840dp`), side `NavigationRail` on tablets/foldables (`>= 840dp`).
