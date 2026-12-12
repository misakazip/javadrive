
# ---- Completion of paths on Google Drive ----
#
# The script above completes commands and options. What follows adds the paths on Drive, by
# asking `javadrive ls` for the entries of the folder typed so far. A folder gets no space
# after it, so that the next Tab continues inside it.

if [ -n "$ZSH_VERSION" ]; then
  _javadrive_zsh() {
    local on_drive= typed folder=/ lead=
    local -a names
    case $words[2] in
      ls | mkdir | mv | rm) (( CURRENT > 2 )) && [[ $PREFIX != -* ]] && on_drive=1 ;;
      cp) [[ $PREFIX == drive:* ]] && on_drive=1 ;;
    esac
    if [[ -z $on_drive ]]; then
      # Not a path on Drive: leave it to the script above.
      _bash_complete -o default -F _complete_javadrive
      return
    fi
    typed=${PREFIX#drive:}
    # "/Documents/re" is completed from the entries of "/Documents/".
    [[ $typed == */* ]] && folder=${typed%/*}/
    names=("${(@f)$(javadrive ls $folder 2>/dev/null)}")
    # Complete only the last name of the path. Before the first "/" is typed, offer it as well.
    compset -P '*/' || { compset -P 'drive:'; lead=/; }
    compadd -S '' -- $lead${^${(M)names:#*/}}
    compadd -- $lead${^${names:#(*/|)}}
  }
  compdef _javadrive_zsh javadrive
else
  _javadrive_bash() {
    local cur=${COMP_WORDS[COMP_CWORD]} typed folder=/ name
    case ${COMP_WORDS[1]} in
      ls | mkdir | mv | rm) [[ $COMP_CWORD -ge 2 && $cur != -* ]] && typed=$cur ;;
      # bash splits words at ":", so the path arrives as its own word after "drive" and ":".
      cp)
        if [[ ${COMP_WORDS[COMP_CWORD-1]} == : && ${COMP_WORDS[COMP_CWORD-2]} == drive ]]; then typed=$cur; fi
        # Right after "drive:", the word under the cursor is the ":" itself.
        if [[ $cur == : && ${COMP_WORDS[COMP_CWORD-1]} == drive ]]; then typed=; fi
        ;;
    esac
    if [[ -z ${typed+set} ]]; then
      # Not a path on Drive: leave it to the script above.
      _complete_javadrive
      return
    fi
    [[ $typed == */* ]] && folder=${typed%/*}/
    COMPREPLY=()
    compopt -o nospace
    while IFS= read -r name; do
      [[ $folder$name == "$typed"* ]] || continue
      if [[ $name == */ ]]; then COMPREPLY+=("$(printf %q "$folder$name")"); else COMPREPLY+=("$(printf '%q ' "$folder$name")"); fi
    done < <(javadrive ls "$folder" 2>/dev/null)
  }
  complete -F _javadrive_bash -o default javadrive
fi
