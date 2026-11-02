---
version: alpha
name: "Mr Care"
description: "A calm, coach-led wellness app with a botanical teal identity and highly legible daily routines."
colors:
  primary: "#075F67"
  secondary: "#009AA3"
  tertiary: "#D99A2B"
  neutral: "#F3F5F0"
  surface: "#FFFFFF"
  surface-muted: "#F7F8F4"
  on-surface: "#08383D"
  muted: "#71888A"
  line: "#DDEBE9"
  primary-soft: "#DDF4F3"
  error: "#E65B52"
  error-soft: "#FBE9E7"
typography:
  display:
    fontFamily: "Chillax-Semibold"
    fontSize: "2.125rem"
    lineHeight: "2.4375rem"
  body:
    fontFamily: "Chillax-Regular"
    fontSize: "0.9375rem"
    lineHeight: "1.375rem"
  utility:
    fontFamily: "Chillax-Semibold"
    fontSize: "0.6875rem"
    lineHeight: "0.9375rem"
rounded:
  sm: "0.75rem"
  md: "1.125rem"
  lg: "1.5rem"
  xl: "1.75rem"
  pill: "999px"
spacing:
  xs: "0.375rem"
  sm: "0.625rem"
  md: "1rem"
  lg: "1.5rem"
  xl: "2rem"
  xxl: "3rem"
components:
  page:
    backgroundColor: "{colors.neutral}"
    textColor: "{colors.on-surface}"
  button-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.surface}"
    typography: "{typography.utility}"
    rounded: "{rounded.pill}"
    height: "3rem"
  button-danger:
    backgroundColor: "{colors.error}"
    rounded: "{rounded.pill}"
  card:
    backgroundColor: "{colors.surface-muted}"
    textColor: "{colors.on-surface}"
    rounded: "{rounded.md}"
  secondary-label:
    textColor: "{colors.secondary}"
    typography: "{typography.utility}"
  muted-text:
    textColor: "{colors.muted}"
    typography: "{typography.body}"
  divider:
    backgroundColor: "{colors.line}"
    height: "1px"
  primary-highlight:
    backgroundColor: "{colors.primary-soft}"
    textColor: "{colors.primary}"
    rounded: "{rounded.lg}"
  tertiary-highlight:
    backgroundColor: "{colors.tertiary}"
    textColor: "{colors.on-surface}"
    rounded: "{rounded.sm}"
  error-message:
    backgroundColor: "{colors.error-soft}"
    rounded: "{rounded.sm}"
  error-text:
    textColor: "{colors.error}"
    typography: "{typography.body}"
---

# Mr Care Design System

## Overview

### Creative North Star

The interface should feel like a well-kept wellness journal used with a trusted coach: soft daylight surfaces, botanical teal ink, measured spacing, and clear handwritten-routine energy without imitation handwriting or decorative clutter.

### Product context and register

- **Audience and primary job:** Members follow assigned meal, product, hydration, habit, and movement routines; administrators and delegated coaches assign plans and review check-ins.
- **Target market and evidence:** The app uses `en-IN` time formatting and India-oriented nutrition examples. English is the current interface language, with translations routed through the app localization layer.
- **Usage scene:** Primarily phone-sized React Native screens used several times per day, often during a quick check-in. Scanability and large touch targets outrank dense data display.
- **Register:** Product. Brand expression belongs in the teal botanical palette, typography, and a small number of featured surfaces.
- **Memorable signature:** A continuous daily timeline links scheduled actions to photographic evidence.
- **Restraint:** Plan editing, confirmations, status, nutrition, and error recovery stay familiar and explicit.
- **Anti-references:** Avoid clinical hospital dashboards, gym-neon visuals, generic equal-card grids, and decorative wellness gradients that obscure state.
- **Token ownership/runtime mapping:** The mature runtime token modules remain canonical. This file mirrors accepted values from `frontend/src/theme/index.js` and `frontend/src/theme/admin.js`; shared components consume those modules directly.

## Colors

Paper is the page canvas, white is the primary content surface, and ink/muted/line establish text hierarchy. Accent teal identifies primary progress and interaction; moss is the darker readable companion. Gold is reserved for highlights, while danger and danger-soft communicate destructive or overdue states. The current product ships a light theme; do not improvise a dark theme per screen.

## Typography

Chillax is self-hosted in regular, medium, semibold, and bold weights. Display type is restrained to page titles and summary moments. Body copy uses regular weight with comfortable line height. Uppercase utility labels use semibold, wider tracking, and concise wording. Nutrition values should use consistent decimal formatting and never rely on color alone. Fixed-product fibre may be shown alongside stored calorie and macro fields when supplied by the product mapping.

## Layout

Phone layouts use safe areas, approximately 20px horizontal page padding, and the shared 6/10/16/24/32/48 rhythm. Related labels and values stay tight; sections receive the larger gaps. Timelines own their vertical rhythm and preserve stable row geometry while data loads or status changes. Text must wrap instead of forcing fixed-height cards.

## Elevation & Depth

Hierarchy is primarily tonal: paper canvas, white surfaces, teal featured panels, and fine line dividers. Shared soft and raised shadows use a downward offset and low opacity. Avoid stacking borders and shadows unless the existing shared component already establishes both.

## Shapes

Controls and containers use 12–28px radii. Pills are reserved for compact statuses and small actions. Timeline nodes may be circular because they represent ordered completion points. Ionicons is the canonical icon family.

## Components

### Foundational visual states

Interactive controls provide pressed, disabled, busy, success, warning, and error states. Disabled actions do not fire. Loading and error feedback preserve surrounding geometry. Keyboard focus and accessible names remain available on web and native accessibility surfaces.

### Buttons and actions

Primary actions use shared button primitives or established teal treatments. Destructive actions use danger semantics and are separated from safe primary actions. Busy labels must not resize the control.

### Navigation and data display

The daily timeline is the canonical schedule display. It shows time, product/meal type, name, check-in state, and a discoverable photo action. Nutrition shows kcal, protein, carbs, and fat when values are specified; photo-only products omit the entire nutrition block.

### Forms and overlays

Reuse app-owned alerts, modals, fields, and toast feedback. Preserve entered values on validation errors, prevent duplicate submission, and explain recovery in plain language.

### Iconography

Use Ionicons with outline icons for routine navigation/actions and filled icons for completed or selected state. Icon-only actions require accessible labels.

### Motion

Staggered entrances are reserved for page-level orchestration. Press and progress feedback should be brief and interruptible; reduced-motion preferences take precedence.

### Content and data visualization

Copy is coach-like, concise, and literal. Times follow the active locale. Nutrition uses `kcal` and `g`, retaining supplied decimal precision without unnecessary trailing zeros.

## Do's and Don'ts

- **Do:** Keep schedules chronological and make product category/status visible.
- **Do:** Route durable visual values through the shared theme modules.
- **Don't:** Invent nutrition for products whose values have not been supplied.
- **Don't:** Send Herbalife product photos through food-image analysis.
