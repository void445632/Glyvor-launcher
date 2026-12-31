<H1 align="center">Glyvor Launcher</H1>

<p align="center"><img src="./branding/glyvor-wordmark.svg" width="520" alt="Glyvor Launcher"></p>

<a href="./README.md">Readme in English</a>

[![Android CI](https://github.com/void445632/Glyvor-launcher/actions/workflows/android.yml/badge.svg)](https://github.com/void445632/Glyvor-launcher/actions)
[![GitHub commit activity](https://img.shields.io/github/commit-activity/m/void445632/Glyvor-launcher)](https://github.com/Glyvor Launcher/Glyvor Launcher/actions)
[![Telegram](https://img.shields.io/badge/Telegram-Glyvor Launcher%20%D0%A1%D0%9D%D0%93-26A5E4?logo=telegram&logoColor=white)](https://t.me/mojolauncher_chat)

* Glyvor Launcher — это поддерживаемый сообществом форк [Glyvor Launcher](https://github.com/Glyvor Launcher/Glyvor Launcher), основанного на [PojavLauncher](https://github.com/PojavLauncherTeam/PojavLauncher), для запуска Minecraft: Java Edition на Android.

* Он может запускать почти любую версию Minecraft, позволяя устанваливать через .jar загрузчики модов такие как [Forge](https://files.minecraftforge.net/) и [Fabric](http://fabricmc.net/), и моды по типу [OptiFine](https://optifine.net).

## Навигация
- [Введение](#introduction)
- [Как получить Glyvor Launcher](#getting-mojolauncher)
- [Сборка](#building) 
- [Текущие планы](#current-roadmap) 
- [Лицензия](#license) 
- [Внести свой вклад в проект](#contributing) 
- [Благодарности & Сторонние компоненты и их лицензии](#credits--third-party-components-and-their-licenses-if-available)

## Введение 
* Glyvor Launcher это лаунчер Minecraft: Java Edition для Android основанный на [PojavLauncher](https://github.com/PojavLauncherTeam/PojavLauncher)
* Лаунчер может запускать почти все доступные версии Minecraft в диапазоне от rd-132211 до снапшотов 26.x (включая версии Combat Test). 
* Моддинг через Forge и Fabric так же поддерживается. 

## Как получить Glyvor Launcher

Получить копию Glyvor Launcher можно четырьмя способами:

1. Можно скачать готовый билд с раздела [релизов](https://github.com/void445632/Glyvor-launcher/releases).

2. Можно скачать с Google Play нажав на кнопку ниже:
[![Google Play](https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png)](https://play.google.com/store/apps/details?id=git.artdeell.mjlaunch)

3. Можно скачать с ранние билды с [Github Actions](https://github.com/void445632/Glyvor-launcher/actions).

4. Можно [собрать](#building) с исходного кода.
## Сборка  
* Скомпилируйте лаунчер (все необходимые компоненты скачаются автоматически)
```
./gradlew :app_mojo:assembleDebug
```
При сборке на Windows:
* Замените `./gradlew` на `.\gradlew.bat`
* Убедитесь, что у вас стоит symlink `mojoexec`, `sdl`, `glfw` в `app_mojo/src/main/jni/`

## Текущие планы
- [x] Система инстансов на замену профилям версий
- [x] Поддержка 1.21.5 "из коробки"
- [x] Импорт mrpack/CurseForge zip
- [x] LTW: добавить поддержку Compute расширений
- [ ] LTW: исправить проблемы с Create
- [ ] LTW: использовать форматы с поддержкой Color Attachment для объектов фреймбуфера (FBO)
- [ ] Менеджер модов/модпаков
- [ ] Импорт инстансов формата MultiMC
- [ ] Поддержка Vintage Story
- [ ] Реализовать общий стандарт библиотек

## Известные проблемы
- Некоторые физические мышки могут иметь низкую скорость курсора
- На Holy GL4ES большие алиасы текстур могут быть искажены (из-за чего в некоторых модпаках могут быть растянутые или излишне квадратные текстуры)
- Скорее всего есть ещё, поэтому у нас есть баг-трекер ;) 

## Лицензия
- Glyvor Launcher лицензирован под [GNU LGPLv3](https://github.com/Glyvor Launcher/Glyvor Launcher/blob/v3_openjdk/LICENSE).

## Внести свой вклад в проект
Мы привествуем желающих внести свой вклад в проект! Нам не помешает любая помощь, не только код. Например, вы можете помочь в разработке и формировании вики. Вы так же можете помочь [перевести проект](https://mojolauncher.ru/translate/translator.html) на ваш язык!


Любые изменения в коде этого репозитория должны быть отправлены в виде pull request-а. Описание должно объяснять что делает код и предоставлять шаги для его запуска.

## Благодарности & Сторонние компоненты и их лицензии (если таковые имеются)
- [PojavLauncher](https://github.com/PojavLauncherTeam/PojavLauncher): [GNU LGPLv3 License](https://github.com/PojavLauncherTeam/PojavLauncher/blob/v3_openjdk/LICENSE)
- Android Support Libraries: [Apache License 2.0](https://android.googlesource.com/platform/prebuilts/maven_repo/android/+/master/NOTICE.txt).
- [GL4ES](https://github.com/PojavLauncherTeam/gl4es): [MIT License](https://github.com/ptitSeb/gl4es/blob/master/LICENSE).<br>
- [OpenJDK](https://github.com/PojavLauncherTeam/openjdk-multiarch-jdk8u): [GNU GPLv2 License](https://openjdk.java.net/legal/gplv2+ce.html).<br>
- [GLFW](https://github.com/Glyvor Launcher/glfw): [zlib license](https://github.com/Glyvor Launcher/glfw/blob/glfw34/LICENSE.md)
- [LWJGL2-GLFW](https://github.com/Glyvor Launcher/lwjgl2-glfw): 3-Clause BSD license
- [LWJGL3](https://github.com/LWJGL/lwjgl3): [BSD-3 License](https://github.com/LWJGL/lwjgl3/blob/master/LICENSE.md).
- [mojoexec](https://github.com/Glyvor Launcher/mojoexec): [MIT License](https://github.com/Glyvor Launcher/mojoexec/blob/master/LICENSE)
- [Mesa 3D Graphics Library](https://gitlab.freedesktop.org/mesa/mesa): [MIT License](https://docs.mesa3d.org/license.html).
- [pro-grade](https://github.com/pro-grade/pro-grade) (Менеджер контейнеризации Java): [Apache License 2.0](https://github.com/pro-grade/pro-grade/blob/master/LICENSE.txt).
- [bhook](https://github.com/bytedance/bhook) (Используется для получения кода ошибки): [MIT license](https://github.com/bytedance/bhook/blob/main/LICENSE).
- [Authlib-Injector](https://github.com/yushijinhun/authlib-injector) (Используется для авторизации через ely.by): [AGPL-3.0](https://github.com/yushijinhun/authlib-injector/blob/develop/LICENSE).
- [alsoft](https://github.com/kcat/openal-soft/) (Библиотека вывода звука): [GNU LIBRARY GENERAL PUBLIC LICENSE](https://github.com/kcat/openal-soft/blob/master/COPYING) и [modified PFFFT](https://github.com/kcat/openal-soft/blob/master/LICENSE-pffft).
- [oboe](https://github.com/google/oboe): [Apache License 2.0](https://github.com/google/oboe/blob/main/LICENSE).
- Отдельная благодарность к [Mineskin](https://mineskin.eu/) за предоставление аватаров Minecraft.
