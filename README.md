> [!NOTE]
> Prisma Files is a maintained fork of the original [Prism File Explorer](https://github.com/Raival-e/Prism-File-Explorer) by Raival-e, which is no longer actively maintained. All credit for the original app goes to Raival-e. Please direct issues and pull requests for this fork here.

<div align="center">

<img src="assets/app_icon.png" width="120" alt="Prisma Files Logo"/>

# Prisma Files

[![Platform](https://img.shields.io/badge/Platform-Android-brightgreen.svg?logo=android)](https://www.android.com/)
[![License](https://img.shields.io/badge/License-GPLv3-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)
[![Release](https://img.shields.io/github/v/release/mindfreq/Prism-File-Explorer?label=Release)](https://github.com/mindfreq/Prism-File-Explorer/releases)
[![APK Downloads](https://img.shields.io/github/downloads/mindfreq/Prism-File-Explorer/total.svg?label=APK%20Downloads)](https://github.com/mindfreq/Prism-File-Explorer/releases)
[![Stars](https://img.shields.io/github/stars/mindfreq/Prism-File-Explorer?style=flat&logo=github)](https://github.com/mindfreq/Prism-File-Explorer/stargazers)
[![Forks](https://img.shields.io/github/forks/mindfreq/Prism-File-Explorer?style=flat&logo=github)](https://github.com/mindfreq/Prism-File-Explorer/network/members)

**A modern, feature-rich, and lightweight file manager for Android, built entirely with Kotlin and Jetpack Compose.**

*Delivering a seamless file management experience with a beautiful Material Design interface*

</div>

---

## 🔒 Privacy

- **No update checking, no ads, no analytics, no tracking.** There are no analytics or advertising libraries in the app.
- **Works fully offline.** Your files and the app's own data stay on your device; nothing is sent anywhere.

The app does request broad storage access, because managing all your files is its job. That permission is used only to browse and operate on files you choose to manage.

> **Coming from Prism File Explorer?** Prisma Files uses a new application ID (`io.github.mindfreq.prismafiles`), so it installs as a fresh app and cannot update the old one in place. Export your settings in the old app and import them in Prisma Files to carry your preferences over.

---

## 📱 Screenshots

<div align="center">
  <img src="assets/image1.png" width="22%" alt="Main Interface"/>
  <img src="assets/image2.png" width="22%" alt="File Operations"/>
  <img src="assets/image3.png" width="22%" alt="Apps Extractor"/>
  <img src="assets/image4.png" width="22%" alt="Text Editor"/>
</div>

<div align="center">
  <img src="assets/image6.png" width="21%" alt="Audio Player"/>
  <img src="assets/image7.png" width="21%" alt="Image Viewer"/>
  <img src="assets/image5.png" width="21%" alt="PDF Viewer"/>
</div>

---

## ✨ Key Features

### 🎨 **Modern User Interface**

- **Jetpack Compose UI**: Fully declarative and responsive interface
- **Material Design 3**: Beautiful, consistent design language
- **Dark/Light Theme**: Automatic theme switching support
- **Smooth Animations**: Fluid transitions and interactions

### 📁 **Comprehensive File Management**

- **Complete File Operations**: Create, copy, move, rename, delete files and folders
- **Advanced Selection**: Multi-select with intuitive gestures
- **Smart Cut/Copy/Paste**: Clipboard operations with visual feedback
- **Batch Operations**: Perform actions on multiple files simultaneously
- **File Properties**: Detailed information about files and directories

### 🗂️ **Advanced Features**

- **Multi-Tab Interface**: Manage multiple directories simultaneously
- **Quick Navigation**: Breadcrumb navigation and quick access shortcuts
- **Search Functionality**: Find files and folders quickly
- **Sorting Options**: Sort by name, size, date, type with ascending/descending order
- **View Modes**: Grid and list view options

### 📺 **Built-in Media Viewers**

- **Image Viewer**: Support for JPEG, PNG, GIF, WebP, and more
- **Video Player**: Play MP4, AVI, MKV, MOV, and other formats
- **Audio Player**: MP3, WAV, FLAC, OGG playback support
- **PDF Viewer**: View PDF documents natively
- **Text Editor**: Syntax highlighting for code files

### 🗜️ **Archive Management**

- **Extract Archives**: Support for ZIP format
- **Create Archives**: Compress files and folders into ZIP format
- **Archive Preview**: Browse archive contents without extraction

### ⚡ **Performance & Efficiency**

- **Lightweight**: Minimal resource usage and fast startup
- **Optimized**: Smooth performance on low-end devices
- **Background Operations**: Non-blocking file operations
- **Memory Efficient**: Smart memory management for large directories

---

## 📥 Download Options

| Platform            | Link                                                                                                                                                                                                                                                                                                                                                                        |
|---------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **GitHub Releases** | [![GitHub](https://img.shields.io/badge/GitHub-Download-black?style=for-the-badge&logo=github)](https://github.com/mindfreq/Prism-File-Explorer/releases)                                                                                                                                                                                                                   |

### 📋 System Requirements

- **Android Version**: 8.0 (API 26) or higher (target SDK 36)
- **Permissions**: Storage access for file management

---

## 🛠️ Built With

| Technology                                                                                                               | Purpose                  | Version       |
|--------------------------------------------------------------------------------------------------------------------------|--------------------------|---------------|
| ![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=flat&logo=kotlin&logoColor=white)                             | **Programming Language** | Latest        |
| ![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-4285F4?style=flat&logo=jetpackcompose&logoColor=white) | **UI Framework**         | Latest Stable |
| ![Android](https://img.shields.io/badge/Android-3DDC84?style=flat&logo=android&logoColor=white)                          | **Platform**             | SDK 36       |
| ![Material Design](https://img.shields.io/badge/Material%20Design-757575?style=flat&logo=materialdesign&logoColor=white) | **Design System**        | Material 3    |


---

## 🔨 Building from Source

### Prerequisites

- **JDK**: 21 (as used by CI)
- **Android SDK**: API level 36 (compileSdk/targetSdk 36)
- **Git**: For cloning the repository

### Build Instructions

1. **Clone the repository**:
   ```bash
   git clone https://github.com/mindfreq/Prism-File-Explorer.git
   cd Prism-File-Explorer
   ```

2. **Build the project**:
   ```bash
   ./gradlew assembleRelease
   ```

3. **Find the APK**:
    - Generated APK will be in `app/build/outputs/apk/release/`
---

## 🤝 Contributing


1. **Fork** the repository
2. **Create** a feature branch (`git checkout -b feature/amazing-feature`)
3. **Commit** your changes (`git commit -m 'Add amazing feature'`)
4. **Push** to the branch (`git push origin feature/amazing-feature`)
5. **Open** a Pull Request

### 📝 **Development Guidelines**

- Follow Kotlin coding conventions
- Write meaningful commit messages

---

## 📄 License

This project is licensed under the **GNU General Public License v3.0**.

```
Prisma Files - A modern Android file manager
Fork of Prism File Explorer, Copyright (C) 2024 Raival-e

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.
```

See the [LICENSE](LICENSE) file for the full license text.

---

## 💬 Support & Community

| Platform               | Purpose                       |
|------------------------|-------------------------------|
| **GitHub Issues**      | Bug reports, feature requests |
| **GitHub Discussions** | Community support, questions  |
| **Email**              | Private inquiries             |

**⭐ If you find this project useful, please consider giving it a star!**

[![Star History](https://img.shields.io/github/stars/mindfreq/Prism-File-Explorer?style=social)](https://github.com/mindfreq/Prism-File-Explorer/stargazers)
