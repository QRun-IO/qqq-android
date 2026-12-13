/*
 * SPDX-License-Identifier: Apache-2.0
 * QQQ - Low-code Application Framework for Engineers.
 * Copyright (C) 2004-2026.  Kingsrook, LLC
 * 651 N Broad St Ste 205 # 6917 | Middletown DE 19709 | United States
 * contact@kingsrook.com
 * https://github.com/Kingsrook/
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Top-level build file where you can add configuration options common to all sub-projects/modules.

/*******************************************************************************
 ** K22-CODE-KT-07 / K22-REPO-09: the plugin classpath resolved here (AGP, Kotlin, serialization, aboutlibraries and
 ** the Maven publishing plugin) is locked in buildscript-gradle.lockfile, in strict mode: it must resolve exactly to
 ** its committed lock state, and a missing lock state is an error.
 *******************************************************************************/
buildscript {
   configurations.classpath {
      resolutionStrategy.activateDependencyLocking()
   }
   dependencyLocking {
      lockMode.set(LockMode.STRICT)
   }
}

plugins {
   alias(libs.plugins.android.application) apply false
   alias(libs.plugins.kotlin.android) apply false
   alias(libs.plugins.android.library) apply false
   alias(libs.plugins.aboutlibraries) apply false
   id("org.jetbrains.kotlin.plugin.serialization") version "1.9.0" apply false
   // B-11: declared (not applied) here so the SDK modules' publishing plugin and its transitive dependencies resolve on
   // this locked classpath; the modules apply it without a version.
   id("com.vanniktech.maven.publish") version "0.30.0" apply false
}


/*******************************************************************************
 ** Keep every owned Kotlin variant and test compiler under the same warning
 ** policy; compatibility suppressions belong on the specific affected source.
 *******************************************************************************/
subprojects {
   tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
      kotlinOptions.allWarningsAsErrors = true
   }
}


/*******************************************************************************
 ** K22-CODE-KT-07 / K22-REPO-09: every configuration of every project is locked (gradle.lockfile per project) in
 ** STRICT mode (B-12): a locked configuration must resolve exactly to its lock state, and resolving one that has no
 ** lock state fails the build instead of silently floating. AGP's detached tool configurations (aapt2, lint, JDK
 ** image transforms) are created outside the project's configuration container and so are not lock-enabled at all.
 ** Locks are written only in a dependency-update change, never by CI; see docs/DEPENDENCY-DECISIONS.md for the
 ** exact command, which runs every build task CI runs so every configuration they resolve has lock state.
 *******************************************************************************/
allprojects {
   dependencyLocking {
      lockAllConfigurations()
      lockMode.set(LockMode.STRICT)
   }
}
