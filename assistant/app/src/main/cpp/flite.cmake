# Unmodified CMU Flite 2.2 sources. No platform playback, voice loading or network input.
set(F "${CMAKE_CURRENT_LIST_DIR}/../../../../build/offline-speech/flite")
if(NOT EXISTS "${F}/include/flite.h")
    message(FATAL_ERROR "Run prepare-quiet-speech.sh before building the local voice")
endif()
set(voice_files "")
foreach(part src/cg src/hrg src/lexicon src/regex src/speech src/stats src/synth src/wavesynth
             lang/usenglish lang/cmu_us_slt)
    file(GLOB sources "${F}/${part}/*.c")
    list(APPEND voice_files ${sources})
endforeach()
foreach(part audio/audio audio/au_none audio/au_streaming audio/auclient audio/auserver
             utils/cst_alloc utils/cst_error utils/cst_string utils/cst_wchar utils/cst_tokenstream
             utils/cst_val utils/cst_features utils/cst_endian utils/cst_socket utils/cst_val_const
             utils/cst_val_user utils/cst_args utils/cst_url utils/cst_file_stdio utils/cst_mmap_posix)
    list(APPEND voice_files "${F}/src/${part}.c")
endforeach()
foreach(part cmu_lts_rules cmu_lts_model cmu_lex cmu_lex_entries cmu_lex_data cmu_postlex)
    list(APPEND voice_files "${F}/lang/cmulex/${part}.c")
endforeach()
add_library(localvoice STATIC ${voice_files})
target_include_directories(localvoice PUBLIC "${F}/include" PRIVATE "${F}/lang/usenglish" "${F}/lang/cmulex")
target_compile_definitions(localvoice PRIVATE CST_NO_SOCKETS CST_AUDIO_NONE)
target_compile_options(localvoice PRIVATE -O2 -fvisibility=hidden)
target_link_libraries(localvoice PUBLIC m)
