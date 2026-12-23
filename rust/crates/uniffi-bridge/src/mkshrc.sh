# Arranque de la terminal integrada de ValCode. Puedes editar este archivo.
[ -r /system/etc/mkshrc ] && . /system/etc/mkshrc
alias ls='ls --color=auto'
alias ll='ls -lh'
alias la='ls -A'
# Carpeta actual en verde y, si el último comando falló, su código en rojo.
PS1=$'\001\r${|
	typeset e=$?
	(( e )) && REPLY=$\'\\001\\e[31m\\001\'$e$\'\\001\\e[0m\\001 \'
	return $e
}\001\e[32m\001${|
	typeset e=$?
	case $PWD in
	$HOME) REPLY="~" ;;
	$HOME/*) REPLY="~${PWD#$HOME}" ;;
	*) REPLY=$PWD ;;
	esac
	# En un teléfono una ruta larga se come la línea: solo la carpeta actual.
	(( ${#REPLY} > 24 )) && REPLY="…/${PWD##*/}"
	return $e
}\001\e[0m\001 $ '
