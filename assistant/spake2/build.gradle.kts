plugins { id("java-library") }
java { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
sourceSets.getByName("main").java.srcDir(rootProject.layout.buildDirectory.dir("wireless-adb/spake-java"))
